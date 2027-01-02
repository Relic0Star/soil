import assert from 'node:assert/strict';

const phases=['control ready','both cancelled','pair ready','sealed','ready','denied','retired','allowed',
    'partial ready','partial','cleanup'];
const events=log=>[...log.matchAll(/^INFO: WITNESS hopperpickup ([^\r\n]+)\r?\n/gm)].map(m=>m[1]);
const hopper='8 70 12',power='9 70 12',floor='8 69 10',stand='8.5 70 10.5';
const drop='8.5 71.25 12.5',area='type=minecraft:item,x=5,y=-64,z=8,dx=7,dy=140,dz=7';
const nearby='@e['+area+']';
const pristine=[hopper,power,floor,'8 70 10','8 71 10','8 69 12','8 71 12','8 72 12']
    .map(pos=>'if block '+pos+' air ').join('')+'unless entity '+nearby;
// Both UUIDs must survive native item serialization without an online player.
const uuid=id=>'[I;'+0x534f494c+',0,0,'+id+']';
const identity=id=>'UUID:'+uuid(id)+',Owner:'+uuid(93)+',Thrower:'+uuid(94);
const diamonds=count=>'Item:{id:"minecraft:diamond",Count:'+count+'b}';
const ground=(id,count,owner)=>'@e[type=minecraft:item,tag=soil_hopper_pickup,tag='+owner+',x=8.5,y=71.25,z=12.5,'+
    'distance=..0.01,nbt={'+identity(id)+',NoGravity:1b,PickupDelay:32767s,'+diamonds(count)+'}]';
const slot=(index,item,count)=>'if data block '+hopper+' Items[{Slot:'+index+'b,id:"minecraft:'+item+'",Count:'+count+'b}] ';
const control=(locked,owner)=>'if block '+hopper+' hopper[facing=down,enabled='+!locked+']{Lock:"'+owner+'"} if block '+power+
    (locked?' redstone_block ':' air ')+'if block 8 69 12 air if block '+floor+' bedrock ';

export function verifyHopperPickup(proof,log) {
    assert.deepEqual(events(log+'\n'),phases);
    assert.deepEqual(proof,{events:phases,stages:['candidates','control','sealed','seeded','denied','allowed','packed','partial'],
        hopper:[0,0,0,0,0,3,63,64],ground:[6,6,6,3,3,0,2,1],fullFillerSlots:[0,0,0,0,0,0,4,4],restored:true});
}

export async function exerciseHopperPickup({say,send,chat,until,positions,log:allLog}) {
    const start=allLog().length,log=()=>allLog().slice(start);
    const owner='soil_pickup_'+Date.now().toString(36);
    const owned='execute if block '+hopper+' hopper{Lock:"'+owner+'"} ';
    const prior=positions.at(-1);
    assert.ok(prior&&!(prior.flags&7),'absolute hopper pickup origin');
    const home=[prior.x,prior.y,prior.z].map(n=>n.toFixed(8)).join(' ');
    const wait=(test,label)=>until(test,'hopper pickup '+label,10000,false);
    const command=action=>send('soilhello hopperpickup '+action);
    const tell=label=>'tellraw SoilTester '+JSON.stringify({text:'SoilHopperPickup '+label});
    const messages=(from,label)=>chat.slice(from).filter(p=>!p.overlay&&p.text==='SoilHopperPickup '+label).length;
    const proof={stages:[],hopper:[],ground:[],fullFillerSlots:[],restored:false};
    async function witness(phase) {
        const n=phases.indexOf(phase)+1;
        await wait(()=>events(log()).length>=n,phase);
        assert.deepEqual(events(log()),phases.slice(0,n),phase);
    }
    async function move(pos) {
        const from=positions.length,[x,y,z]=pos.split(' ').map(Number);
        say('tp SoilTester '+pos);
        await wait(()=>positions.slice(from).some(p=>!(p.flags&7)&&Math.hypot(p.x-x,p.y-y,p.z-z)<0.01),'arrival '+pos);
    }
    async function fence(label,conditions,pos=stand) {
        const from=chat.length;
        say('execute positioned '+pos+' if entity @a[name=SoilTester,distance=..0.05,gamemode=creative] '+
            'unless data entity SoilTester Inventory[0] '+conditions+' run '+tell(label));
        await wait(()=>messages(from,label)>0,label==='restored'?
            'restored (unrecognized contents, drops or player items retained for inspection)':label+' native state');
    }
    function spawn(id,count) {
        say('summon minecraft:item '+drop+' {'+identity(id)+',Tags:["soil_hopper_pickup","'+owner+'"],NoGravity:1b,'+
            'Motion:[0.0d,0.0d,0.0d],PickupDelay:32767s,'+diamonds(count)+'}');
    }
    function removeDrop(id) {
        // The partial stack may still be intact if its pickup failed.
        for (const count of id===92?[1,2]:[3])
            say('execute as '+ground(id,count,owner)+' unless data entity @s Item.tag '+
                'unless data entity @s Item.ForgeCaps unless data entity @s Item.ForgeData run kill @s');
    }
    async function snapshot(label,stored,left,{packed=false,pair=false}={}) {
        const ids=pair?[91,95]:left?[packed?92:91]:[];
        let content=stored ? slot(0,'diamond',stored) : '';
        if (packed) for (let i=1;i<5;i++) content+=slot(i,'cobblestone',64);
        const size=packed ? 5 : stored ? 1 : 0;
        content+='unless data block '+hopper+' Items['+size+'] ';
        const from=chat.length;
        // Count even untagged duplicates anywhere down to the superflat floor.
        say('execute as '+nearby+' run '+tell('drop '+label));
        await fence(label,control(label!=='denied',owner)+content+
            (ids.length ? ids.map(id=>'if entity '+ground(id,left,owner)).join(' ') : 'unless entity '+nearby));
        const copies=messages(from,'drop '+label);
        assert.equal(copies,ids.length,label+' ground entities');
        assert.equal(stored+copies*left,packed?65:pair?6:3,label+' diamond conservation');
        proof.stages.push(label);
        proof.hopper.push(stored);
        proof.ground.push(copies*left);
        proof.fullFillerSlots.push(packed?4:0);
    }
    const lock=()=>say('execute if block '+power+' air run setblock '+power+' redstone_block keep');
    const unlock=()=>say('execute if block '+power+' redstone_block run setblock '+power+' air');
    let armed=false,packing=false;
    const failures=[];
    async function restore() {
        lock();
        try {
            if (armed) {
                const from=log().length;
                await command('abort');
                await wait(()=>events(log().slice(from)).includes('aborted'),'failure cleanup acknowledgement');
            }
        } catch (error) { failures.push(error); }
        try {
            for (const id of [91,92,95]) removeDrop(id);
            // Only the run-marked hopper and the exact native stacks seeded or observed here
            // are disposable. Anything else stays in place and fails the restoration fence.
            function remove(index,item,count) {
                const path='Items[{Slot:'+index+'b}]';
                say(owned+slot(index,item,count)+'unless data block '+hopper+' '+path+'.tag '+
                    'unless data block '+hopper+' '+path+'.ForgeCaps run item replace block '+hopper+
                    ' container.'+index+' with minecraft:air');
            }
            remove(0,'diamond',3);
            if (packing) {
                for (const count of [63,64]) remove(0,'diamond',count);
                for (let i=1;i<5;i++) remove(i,'cobblestone',64);
            }
            say(owned+'unless data block '+hopper+' Items[0] run setblock '+hopper+' air');
            say('execute if block '+hopper+' air if block '+power+' redstone_block run setblock '+power+' air');
        } finally {
            try { await move(home); }
            finally { say('execute if block '+floor+' bedrock run setblock '+floor+' air'); }
        }
        await fence('restored',pristine,home);
    }
    await fence('pristine',pristine,home);
    try {
        say('setblock '+floor+' bedrock keep');
        await move(stand);
        say('setblock '+hopper+' hopper[facing=down]{Lock:"'+owner+'"} keep');
        lock();
        await fence('locked',control(true,owner)+'unless data block '+hopper+' Items[0] unless entity '+nearby);
        spawn(91,3);
        spawn(95,3);
        await snapshot('candidates',0,3,{pair:true});
        armed=true;
        await command('setup');
        await witness('control ready');
        unlock();
        // Establish that both UUIDs reach this hopper in one tick when the
        // first cancellation leaves it enabled. The second callback locks it.
        await witness('both cancelled');
        await snapshot('control',0,3,{pair:true});
        await command('pair');
        await witness('pair ready');
        unlock();
        // Only the first callback may restore power. Read both UUIDs back
        // before the driver changes the locked hopper or removes the extra drop.
        await witness('sealed');
        await snapshot('sealed',0,3,{pair:true});
        removeDrop(95);
        await snapshot('seeded',0,3);
        await command('retry');
        await witness('ready');
        unlock();
        // A denied UUID can be retried every tick. The listener keeps vetoing
        // it until the next-task expiry check and our native readback both pass.
        await witness('retired');
        await snapshot('denied',0,3);
        await command('allow');
        await witness('allowed');
        lock();
        await snapshot('allowed',3,0);

        packing=true;
        say(owned+slot(0,'diamond',3)+'unless data block '+hopper+' Items[0].tag unless data block '+hopper+
            ' Items[0].ForgeCaps unless data block '+hopper+' Items[1] run item replace block '+hopper+
            ' container.0 with minecraft:diamond 63');
        for (let i=1;i<5;i++) say(owned+'unless data block '+hopper+' Items[{Slot:'+i+'b}] run item replace block '+
            hopper+' container.'+i+' with minecraft:cobblestone 64');
        spawn(92,2);
        await snapshot('packed',63,2,{packed:true});
        await command('partial');
        await witness('partial ready');
        unlock();
        await witness('partial');
        lock();
        await snapshot('partial',64,1,{packed:true});
        await command('cleanup');
        await witness('cleanup');
        armed=false;
    } catch (error) { failures.push(error); }
    finally {
        try { await restore(); }
        catch (error) { failures.push(error); }
    }
    if (failures.length>1) throw new AggregateError(failures,
        'Hopper pickup failures ('+failures.map(String).join(' / ')+')',{cause:failures[0]});
    if (failures.length) throw failures[0];
    proof.events=events(log());
    proof.restored=true;
    verifyHopperPickup(proof,log());
    return proof;
}

import assert from 'node:assert/strict';

const stages=['MOVED','REPLACED','HELD_82','CANCELLED','HELD_83','SPECTATOR'];
const spectatorCallbacks=log=>[...log.matchAll(/^INFO: WITNESS forge spectator pickup (player|entity)\r?$/gm)]
    .map(match=>match[1]);
const partialCallbacks=log=>[...log.matchAll(/^INFO: WITNESS forge partial pickup (player|entity)\r?$/gm)]
    .map(match=>match[1]);
const seen=log=>[...log.matchAll(/^\[\d\d:\d\d:\d\d\] \[Server thread\/INFO\] \[SoilCheck\/\]: SOIL_PICKUP_FORGE_(\w+)\r?\n/gm)]
    .map(match=>match[1]);
const stand='18.5 64 27.5',floor='18 63 27',drop='18.5 64.25 27.5';
const area='type=minecraft:item,x=22.5,y=64.25,z=27.5,distance=..5';
const nearby='@e['+area+']',tagged='@e['+area+',tag=soil_forge_pickup]';
const empty='unless data entity SoilTester Inventory[0] ';
const here=(pos,mode,bag=empty)=>'positioned '+pos+' if entity @a[name=SoilTester,distance=..0.05,gamemode='+mode+
    ',nbt={SelectedItemSlot:0}] '+bag;
const pristine='if block '+floor+' air if block 18 64 27 air if block 18 65 27 air if block 26 64 27 air ';
const identity=id=>'UUID:[I;'+0x534f494c+',0,0,'+id+']';
const stack=(id,kind,count)=>'id:"minecraft:'+kind+'",Count:'+count+'b,tag:{soil_forge_pickup:'+id+'s}';
const item=(id,kind,count)=>'Item:{'+stack(id,kind,count)+'}';
const ground=(id,x,kind,count,delay)=>'if entity @e[type=minecraft:item,tag=soil_forge_pickup,x='+x+
    ',y=64.25,z=27.5,distance=..0.01,nbt={'+identity(id)+',PickupDelay:'+delay+'s,'+item(id,kind,count)+'}] ';
const outcomes=[
    {id:81,x:26.5,kind:'paper',count:2,delay:0},
    {id:82,x:18.5,kind:'iron_ingot',count:5,delay:32767},
    {id:83,x:18.5,kind:'paper',count:2,delay:32767},
    {id:84,x:18.5,kind:'paper',count:2,delay:0}
];
const heart='heart_of_the_sea',filler='cobblestone';
function packed(count) {
    const entries=Array.from({length:36},(_,i)=>'{Slot:'+i+'b,'+stack(85,i ? filler : heart,i ? 64 : count)+'}');
    return 'if entity @a[name=SoilTester,nbt={Inventory:['+entries.join(',')+']}] unless data entity SoilTester Inventory[36] ';
}

export function verifyForgePickup(proof,log) {
    assert.deepEqual(seen(log+'\n'),stages);
    assert.doesNotMatch(log,/Unexpected Bukkit pickup after Forge intervention/);
    assert.deepEqual(spectatorCallbacks(log),[],'Bukkit saw a pickup after Forge switched to spectator');
    assert.deepEqual(partialCallbacks(log),[],'Bukkit saw an unrepresentable one-heart pickup preview');
    assert.deepEqual(proof,{events:stages,ground:outcomes,playerItems:0,spectatorCallbacks:[],
        partial:{before:[63,2],after:[64,1],sameEntity:true,callbacks:[]},restored:true});
}

// ModWitness intervenes before Forge finishes deciding whether to add the
// original stack. The blocked pickup must retain the very same ground UUID.
export async function exerciseForgePickup({say,chat,until,positions,log}) {
    const wait=(test,label)=>until(test,'Forge pickup '+label,10000,false);
    const start=positions.at(-1);
    assert.ok(start && !(start.flags&7),'absolute Forge pickup origin');
    const origin=[start.x,start.y,start.z].map(n=>n.toFixed(8)).join(' ');
    const home=here(origin,'creative')+pristine+'unless entity '+nearby+' ';
    const player=here(stand,'survival');
    const tell=label=>'tellraw SoilTester '+JSON.stringify({text:'SoilForgePickup '+label});
    const lines=from=>chat.slice(from).filter(m=>!m.overlay).map(m=>m.text);
    async function fence(label,conditions) {
        const from=chat.length;
        say('execute '+conditions+'run '+tell(label));
        await wait(()=>lines(from).includes('SoilForgePickup '+label) || spectatorCallbacks(log()).length>0,label);
        assert.deepEqual(spectatorCallbacks(log()),[],'Bukkit saw a pickup after Forge switched to spectator');
    }
    async function move(pos) {
        const from=positions.length;
        say('tp SoilTester '+pos);
        const [x,y,z]=pos.split(' ').map(Number);
        await wait(()=>positions.slice(from).some(p=>!(p.flags&7) && Math.hypot(p.x-x,p.y-y,p.z-z)<0.01),'arrival '+pos);
    }
    async function release(id,kind,bag=empty) {
        say('summon minecraft:item '+drop+' {'+identity(id)+',Tags:["soil_forge_pickup"],NoGravity:1b,'+
            'Motion:[0.0d,0.0d,0.0d],PickupDelay:32767s,'+item(id,kind,2)+'}');
        await fence('frozen '+id,here(stand,'survival',bag)+ground(id,18.5,kind,2,32767));
        say('data merge entity @e['+area+',tag=soil_forge_pickup,limit=1] {PickupDelay:0s}');
    }
    async function retained(id,conditions) {
        const from=chat.length;
        say('execute as '+nearby+' run '+tell('entity '+id));
        await fence('retained '+id,conditions);
        assert.equal(lines(from).filter(line=>line==='SoilForgePickup entity '+id).length,1,'unique drop '+id);
    }
    const remove=()=>say('execute if entity '+tagged+' run kill '+tagged);
    const proof={events:[],ground:[],playerItems:0,restored:false};
    await fence('pristine',home);
    try {
        say('setblock '+floor+' bedrock keep');
        await move(stand);
        say('gamemode survival SoilTester');
        for (const result of outcomes) {
            const {id,x,kind,count,delay}=result;
            await fence('empty '+id,player+'unless entity '+nearby+' ');
            await release(id,'paper');
            const expected=stages.slice(0,({81:1,82:3,83:5,84:6})[id]);
            await wait(()=>seen(log()).length>=expected.length,'callback '+id);
            const after=id===84 ? here(stand,'spectator') : player;
            await retained(id,after+ground(id,x,kind,count,delay));
            proof.events=seen(log());
            assert.deepEqual(proof.events,expected);
            proof.ground.push(result);
            remove();
        }

        // ModWitness attaches a capability only to a newly constructed single
        // heart. The native 63 + 2 merge is valid, but a preview of 1 is lossy.
        say('gamemode survival SoilTester');
        await fence('empty 85',player+'unless entity '+nearby+' ');
        for (let i=0;i<36;i++) {
            const slot=i<9 ? 'hotbar.'+i : 'inventory.'+(i-9);
            say('item replace entity SoilTester '+slot+' with minecraft:'+(i ? filler : heart)+
                '{soil_forge_pickup:85s} '+(i ? 64 : 63));
        }
        await release(85,heart,packed(63));
        // No callback signals completion. Wait for the native transfer itself.
        const transfer=here(stand,'survival',packed(64))+ground(85,18.5,heart,1,0);
        const from=chat.length;
        let nextQuery=0;
        await wait(()=>{
            if (lines(from).includes('SoilForgePickup partial 85') || partialCallbacks(log()).length>0) return true;
            if (Date.now()>=nextQuery) {
                say('execute '+transfer+'run '+tell('partial 85'));
                nextQuery=Date.now()+150;
            }
            return false;
        },'native partial transfer');
        assert.deepEqual(partialCallbacks(log()),[],'Bukkit saw an unrepresentable one-heart pickup preview');
        await retained(85,transfer);
        proof.partial={before:[63,2],after:[64,1],sameEntity:true,callbacks:partialCallbacks(log())};
    } finally {
        remove();
        for (const {id} of [...outcomes,{id:85}]) for (const kind of id===85 ? [heart,filler] : ['paper','iron_ingot']) {
            const tag='{soil_forge_pickup:'+id+'s}';
            say('execute if data entity SoilTester Inventory[{id:"minecraft:'+kind+'",tag:'+tag+'}] run clear SoilTester minecraft:'+kind+tag);
        }
        say('execute if entity @a[name=SoilTester,gamemode=!creative] run gamemode creative SoilTester');
        try { await move(origin); }
        finally { say('execute if block '+floor+' bedrock run setblock '+floor+' air'); }
    }
    await fence('restored',home);
    proof.spectatorCallbacks=spectatorCallbacks(log());
    proof.restored=true;
    verifyForgePickup(proof,log());
    return proof;
}

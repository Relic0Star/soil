import assert from 'node:assert/strict';

const stages=[
    '1 player cancel 3+0','1 player allow 3+0','1 entity allow 3+0',
    '2 player allow 4+0','2 entity cancel 4+0',
    '3 player allow 5+0','3 entity allow 5+0',
    '4 player allow 3+5','4 entity allow 3+5',
    '4 player allow 5+0','4 entity allow 5+0'
];
const callbacks=log=>[...log.matchAll(/^INFO: WITNESS pickup ([^\r\n]+) (\d+)\r?\n/gm)]
    .map(m=>({stage:m[1],entityId:Number(m[2])}));
const rewards=log=>[...log.matchAll(/^INFO: WITNESS gold reward for pickup (\d+)\r?$/gm)].map(m=>Number(m[1]));
const pairEvents=log=>[...log.matchAll(/^INFO: WITNESS pair (teleport|spectator) (player|entity) (\d+) (\d+)\r?\n/gm)]
    .map(m=>({action:m[1],stage:m[2],id:Number(m[3]),entityId:Number(m[4])}));
const expected=[
    ['legacy veto',0,3],['released',3,0],['entity veto',0,4],['whole',5,0],
    ['partial',64,5],['full',64,5],['last five',69,0]
];

export function verifyPickup(proof,log) {
    const seen=callbacks(log+'\n');
    assert.deepEqual(seen.map(e=>e.stage),stages);
    const ids=[...new Set(seen.map(e=>e.entityId))];
    assert.equal(ids.length,4);
    for (const {stage,entityId} of seen) assert.ok(entityId>0 && entityId===ids[Number(stage[0])-1]);
    assert.deepEqual(proof.events,seen);
    assert.deepEqual(proof.shards,expected);
    assert.deepEqual(rewards(log),[ids[2]]);
    assert.equal(proof.rewardCount,1);
    assert.ok(proof.rewardTicks>=8);
    assert.doesNotMatch(log,/Pickup probe repeated whole pickup after reward/);
    assert.ok(proof.fullTicks>=8 && proof.restored===true);

    const touches=pairEvents(log+'\n');
    assert.deepEqual(touches.map(e=>[e.action,e.stage]),pairs.map(p=>[p.action,'player']),
        'pickup after player state changed '+JSON.stringify(proof.pairs));
    assert.equal(proof.pairs.length,pairs.length);
    assert.deepEqual(proof.pairs.flatMap(p=>p.events),touches);
    for (const [i,{action,ids:items}] of pairs.entries()) {
        const result=proof.pairs[i],event=touches[i];
        assert.equal(result.action,action);
        assert.ok(items.includes(event.id) && event.entityId>0 && !ids.includes(event.entityId));
        ids.push(event.entityId);
        assert.ok(result.ticks>=8 && result.empty===true,action+' inventory '+JSON.stringify(result));
        assert.equal(result.copies,2,action+' ground entity count');
        assert.deepEqual(result.ground,items,action+' unchanged ground stacks');
    }
}

const stand='26.5 64 21.5',drop='26.5 64.25 21.5',floor='25 63 20 27 63 22';
const landing='18.5 64 21.5',landingFloor='18 63 21';
const pairs=[
    {action:'teleport',ids:[5,6],at:landing,mode:'survival'},
    {action:'spectator',ids:[7,8],at:stand,mode:'spectator'}
];
const pairKinds=['minecraft:emerald','minecraft:quartz'];
const area='type=minecraft:item,x=26.5,y=64.25,z=21.5,distance=..4';
const nearby='@e['+area+']',target='@e['+area+',tag=soil_pickup';
const tagged=target+']',one=target+',limit=1]';
const pristine=Array.from({length:9},(_,i)=>'if block '+(25+i%3)+' 63 '+(20+Math.floor(i/3))+' air ').join('')+
    'if block 26 64 21 air if block 26 65 21 air '+
    'if block '+landingFloor+' air if block 18 64 21 air if block 18 65 21 air ';
const tag='{soil_pickup:73s,CustomModelData:209}';
const shard='minecraft:amethyst_shard',filler='minecraft:cobblestone';
const nugget='{Slot:0b,id:"minecraft:gold_nugget",Count:1b}';
const uuid=id=>'[I;'+0x534f494c+',0,0,'+id+']';
const stack=(kind,count)=>'id:"'+kind+'",Count:'+count+'b,tag:'+tag;
const here=(pos,mode)=>'positioned '+pos+' if entity @a[name=SoilTester,distance=..0.05,gamemode='+mode+
    ',nbt={SelectedItemSlot:0}] ';
const empty='unless data entity SoilTester Inventory[0] ';

// Every occupied slot is matched by its native index, item, typed tag and count.
function inventory(first,{packed=false,tail=false,reward=false}={}) {
    if (!first) return empty;
    const entries=reward?[nugget]:[];
    entries.push('{Slot:'+(reward?1:0)+'b,'+stack(shard,first)+'}');
    if (packed) for (let i=1;i<36;i++)
        entries.push('{Slot:'+i+'b,'+(tail && i===1 ? stack(shard,5) : stack(filler,64))+'}');
    return 'if entity @a[name=SoilTester,nbt={Inventory:['+entries.join(',')+']}] '+
        'unless data entity SoilTester Inventory['+entries.length+'] ';
}

export async function exercisePickup({say,chat,until,positions,testPlayer,log}) {
    const wait=(fn,label)=>until(fn,'pickup '+label,10000,false);
    const previous=positions.at(-1);
    assert.ok(previous && !(previous.flags&7),'absolute pickup origin');
    const origin=[previous.x,previous.y,previous.z].map(n=>n.toFixed(8)).join(' ');
    const owner='[I;'+testPlayer.replaceAll('-','').match(/.{8}/g).map(hex=>parseInt(hex,16)|0).join(',')+']';
    const identity=id=>'UUID:'+uuid(id)+',Owner:'+owner+',Thrower:'+uuid(77);
    const ground=(id,count,delay=32767)=>'if entity '+target+',nbt={'+identity(id)+
        ',PickupDelay:'+delay+'s,Item:{'+stack(shard,count)+'}}] ';
    const player=here(stand,'survival');
    const proof={events:[],shards:[],pairs:[],rewardTicks:0,rewardCount:0,fullTicks:0,restored:false};
    const tell=label=>'tellraw SoilTester '+JSON.stringify({text:'SoilPickup '+label});
    const lines=from=>chat.slice(from).filter(m=>!m.overlay).map(m=>m.text);
    async function fence(label,condition) {
        const from=chat.length;
        say('execute '+condition+'run '+tell(label));
        await wait(()=>lines(from).includes('SoilPickup '+label),label);
    }
    async function move(pos) {
        const from=positions.length;
        say('tp SoilTester '+pos);
        const [x,y,z]=pos.split(' ').map(Number);
        await wait(()=>positions.slice(from).some(p=>!(p.flags&7) && Math.hypot(p.x-x,p.y-y,p.z-z)<0.01),
            'arrival '+pos);
    }
    const release=()=>say('data merge entity '+one+' {PickupDelay:0s}');
    const remove=()=>say('execute if entity '+tagged+' run kill '+tagged);
    function clear(kind) {
        say('execute if data entity SoilTester Inventory[{id:"'+kind+'",tag:'+tag+'}] run clear SoilTester '+kind+tag);
    }
    async function spawn(id,count,bag=empty) {
        await fence('ready '+id,player+bag+'unless entity '+nearby+' ');
        say('summon minecraft:item '+drop+' {'+identity(id)+',Tags:["soil_pickup"],NoGravity:1b,'+
            'Motion:[0.0d,0.0d,0.0d],PickupDelay:32767s,Item:{'+stack(shard,count)+'}}');
        await fence('frozen '+id,player+bag+ground(id,count));
        release();
    }
    async function check(n,label,first,options={}) {
        const {id,left=0,delay=32767,tail=false}=options;
        await wait(()=>callbacks(log()).length>=n,label+' callbacks');
        const from=chat.length;
        // Count all nearby items, including unexpected untagged duplicates.
        say('execute as '+nearby+' run '+tell('drop '+label));
        const onGround=left ? ground(id,left,delay) : 'unless entity '+nearby+' ';
        await fence(label,player+inventory(first,options)+onGround);
        const copies=lines(from).filter(t=>t==='SoilPickup drop '+label).length;
        assert.equal(copies,left ? 1 : 0,label+' entity count');
        proof.events=callbacks(log());
        assert.deepEqual(proof.events.map(e=>e.stage),stages.slice(0,n),label);
        proof.shards.push([label,first+(tail ? 5 : 0),copies*left]);
    }
    async function observeTicks(label) {
        // Measure server ticks instead of assuming a particular tick rate.
        const from=log().length;
        let nextQuery=0,elapsed=0;
        await wait(()=>{
            const ticks=[...log().slice(from).matchAll(/The time is (\d+)\r?\n/g)].map(m=>Number(m[1]));
            if (ticks.length>1 && ticks.at(-1)-ticks[0]>=8) {
                elapsed=ticks.at(-1)-ticks[0];
                return true;
            }
            if (Date.now()>=nextQuery) { say('time query gametime');nextQuery=Date.now()+150; }
            return false;
        },label);
        return elapsed;
    }

    async function pair({action,ids,at,mode}) {
        const group=target+',tag=soil_pickup_pair';
        const groundPair=delay=>ids.map((id,i)=>'if entity '+group+',nbt={'+identity(id)+
            ',Pos:[26.5d,64.25d,21.5d],NoGravity:1b,PickupDelay:'+delay+'s,Item:{'+stack(pairKinds[i],i+2)+'}}] ');
        await fence(action+' ready',player+empty+'if block '+landingFloor+' bedrock unless entity '+nearby+' ');
        for (const [i,id] of ids.entries()) {
            say('summon minecraft:item '+drop+' {'+identity(id)+',Tags:["soil_pickup","soil_pickup_pair"],'+
                'NoGravity:1b,Motion:[0.0d,0.0d,0.0d],PickupDelay:32767s,Item:{'+stack(pairKinds[i],i+2)+'}}');
        }
        await fence(action+' frozen',player+empty+groundPair(32767).join(''));
        // One command makes both items eligible before the same player collision pass.
        const start=positions.length;
        say('execute as '+group+'] run data merge entity @s {PickupDelay:0s}');
        await wait(()=>pairEvents(log()).some(e=>e.action===action),action+' first touch');
        if (action==='teleport') {
            const [x,y,z]=at.split(' ').map(Number);
            await wait(()=>positions.slice(start).some(p=>!(p.flags&7) && Math.hypot(p.x-x,p.y-y,p.z-z)<0.01),
                'pickup teleport packet');
        }
        const ticks=await observeTicks(action+' unchanged drops');
        // Collect both rounds before asserting so an old server reports each stale touch.
        const from=chat.length;
        say('execute as '+nearby+' run '+tell(action+' drop'));
        for (const [i,condition] of groundPair(0).entries())
            say('execute '+condition+'run '+tell(action+' ground '+ids[i]));
        say('execute '+empty+'run '+tell(action+' empty'));
        await fence(action+' examined',here(at,mode));
        const messages=lines(from);
        proof.pairs.push({action,ticks,events:pairEvents(log()).filter(e=>e.action===action),
            empty:messages.includes('SoilPickup '+action+' empty'),
            copies:messages.filter(t=>t==='SoilPickup '+action+' drop').length,
            ground:ids.filter(id=>messages.includes('SoilPickup '+action+' ground '+id))});
        remove();
        for (const kind of pairKinds) clear(kind);
        await fence(action+' removed',here(at,mode)+empty+'unless entity '+nearby+' ');
        if (action==='teleport') await move(stand);
        else say('gamemode survival SoilTester');
        await fence(action+' returned',player+empty+'unless entity '+nearby+' ');
    }

    const restored=here(origin,'creative')+pristine+empty+'unless entity '+nearby+' ';
    await fence('pristine',restored);
    try {
        say('fill '+floor+' minecraft:bedrock keep');
        say('setblock '+landingFloor+' minecraft:bedrock keep');
        await move(stand);
        say('gamemode survival SoilTester');
        await spawn(1,3);
        await check(1,'legacy veto',0,{id:1,left:3});
        release();
        await check(3,'released',3);
        clear(shard);

        await spawn(2,4);
        await check(5,'entity veto',0,{id:2,left:4});
        remove();
        await spawn(3,5);
        await check(7,'whole',5,{reward:true});
        // The event awarded one nugget in slot 0. Vanilla must put all five tagged
        // shards in slot 1 without retrying the same ground entity on later ticks.
        proof.rewardTicks=await observeTicks('whole pickup reward observation');
        await fence('reward stable',player+inventory(5,{reward:true})+'unless entity '+nearby+' ');
        assert.deepEqual(callbacks(log()),proof.events);
        const grants=rewards(log());
        assert.deepEqual(grants,[proof.events[6].entityId]);
        proof.rewardCount=grants.length;

        // Leave exactly three spaces in a matching stack. The empty offhand is not a free slot.
        say('item replace entity SoilTester hotbar.0 with '+shard+tag+' 61');
        for (let i=1;i<36;i++) {
            const slot=i<9 ? 'hotbar.'+i : 'inventory.'+(i-9);
            say('item replace entity SoilTester '+slot+' with '+filler+tag+' 64');
        }
        await spawn(4,8,inventory(61,{packed:true}));
        await check(9,'partial',64,{id:4,left:5,packed:true});
        release();
        await fence('full eligible',player+inventory(64,{packed:true})+ground(4,5,0));
        proof.fullTicks=await observeTicks('full inventory observation');
        await check(9,'full',64,{id:4,left:5,delay:0,packed:true});
        say('item replace entity SoilTester hotbar.1 with minecraft:air');
        await check(11,'last five',64,{packed:true,tail:true});
        clear(shard);
        clear(filler);
        for (const scenario of pairs) await pair(scenario);
    } finally {
        remove();
        say('execute if data entity SoilTester Inventory['+nugget+'] run item replace entity SoilTester hotbar.0 with minecraft:air');
        clear(shard);
        clear(filler);
        for (const kind of pairKinds) clear(kind);
        say('gamemode creative SoilTester');
        try { await move(origin); }
        finally {
            say('fill '+floor+' minecraft:air replace minecraft:bedrock');
            say('execute if block '+landingFloor+' bedrock run setblock '+landingFloor+' air');
        }
    }
    await fence('restored',restored);
    proof.restored=true;
    verifyPickup(proof,log());
    return proof;
}

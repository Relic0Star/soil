import assert from 'node:assert/strict';

// Entity, item and metadata IDs from the locked 1.20.1 protocol.
const fixtures=[
    {kind:'frame',type:'item_frame',typeId:56,marker:101,item:'diamond',itemId:764,hand:0},
    {kind:'glow',type:'glow_item_frame',typeId:43,marker:102,item:'emerald',itemId:765,hand:1},
    {kind:'stand',type:'armor_stand',typeId:2,marker:103,item:'iron_helmet',itemId:824,hand:0},
    {kind:'pumpkin',type:'armor_stand',typeId:2,marker:104,item:'carved_pumpkin',itemId:301,hand:0}
];
const [frame,glow,armorStand,pumpkin]=fixtures;
const removalSteps=['rotate allow','glowturn allow','rewear allow','split allow'];
const precise=f=>f.type==='armor_stand';
const uuid=f=>'00000000-0000-4000-8000-000000000'+f.marker;
const identity=f=>'UUID:[I;0,16384,-2147483648,'+parseInt(String(f.marker),16)+']';
const tag=f=>'soil_entity_'+f.kind;
const point=f=>precise(f)?[8.5,82,11.5]:[8.5,83.5,11.96875];
const data=f=>'{soil_entity:'+f.marker+'s'+(f===armorStand?',Damage:0':'')+'}';
const stack=(f,n=1)=>'id:"minecraft:'+f.item+'",Count:'+n+'b,tag:'+data(f);
const packetItem=(f,n=1)=>[f.itemId,n,{soil_entity:{type:'short',value:f.marker},
    ...(f===armorStand?{Damage:{type:'int',value:0}}:{})}];
const stepsFor=(f,action,...phases)=>phases.map(phase=>({f,action,phase,name:action+' '+phase}));
const steps=[
    ...stepsFor(frame,'frame','forge','deny','guard','allow'),
    ...stepsFor(frame,'rotate','deny','guard','allow'),
    ...stepsFor(glow,'glow','forge','deny','guard','allow'),
    ...stepsFor(glow,'glowturn','guard','allow'),
    ...stepsFor(armorStand,'stand','forge','deny','guard','allow'),
    ...stepsFor(armorStand,'take','locked','guard','allow'),
    ...stepsFor(armorStand,'rewear','allow'),
    ...stepsFor(pumpkin,'creative','guard','allow'),
    ...stepsFor(pumpkin,'split','guard','allow')
];
const rotating=action=>action==='rotate' || action==='glowturn';
function stepEvents({f,action,phase,name},id) {
    const target=name+' entityId='+id;
    const lines=['armed '+name];
    if (phase!=='forge' && action!=='glowturn' && f!==pumpkin) lines.push('seen '+target);
    if (phase==='guard' || phase==='allow') lines.push((precise(f)?'manipulate ':'change ')+target);
    lines.push('checked '+name);
    return lines;
}
const upstream=[frame,glow,armorStand].map(f=>f.kind+' cancelled=true result=PASS');
const bukkitLine=/^INFO: WITNESS entityprobe ([^\r\n]+)\r?\n/gm;
const forgeLine=/^\[\d\d:\d\d:\d\d\] \[Server thread\/INFO\] \[SoilCheck\/\]: SOIL_ENTITY_USE_FORGE ([^\r\n]+)\r?\n/gm;
const nestedLine=/^\[\d\d:\d\d:\d\d\] \[Server thread\/INFO\] \[SoilCheck\/\]: SOIL_FRAME_NESTED_(\w+)\r?\n/gm;
const events=log=>[...log.matchAll(bukkitLine)].map(m=>m[1]);
const forge=log=>[...log.matchAll(forgeLine)].map(m=>m[1]);
const use=(f,target)=>({target,mouse:precise(f)?2:0,hand:f.hand,sneaking:false,...(precise(f)?{x:0,y:1.75,z:0}:{})});
function placed({action,phase},after) {
    const moved=after && phase==='allow';
    return action==='take'?!moved:rotating(action) || moved;
}
const rotation=({action,phase},after)=>Number(rotating(action) && after && phase==='allow');
function handCount(step,after) {
    if (step.f===frame) return placed(step,after)?2:3;
    if (step.f===pumpkin) return step.action==='split' && placed(step,after)?1:2;
    return placed(step,after)?0:1;
}
function view(step,after) {
    const {f}=step,n=handCount(step,after),shown=placed(step,after)?packetItem(f):null;
    return {main:n && !f.hand?packetItem(f,n):null,off:n && f.hand?packetItem(f,n):null,
        ...(precise(f)?{head:shown}:{display:shown,rotation:rotation(step,after)})};
}

function verifyUpdates(row,after,name) {
    assert.deepEqual(row.after,after,name+' final client state');
    assert.ok(Array.isArray(row.updates),name+' missing updates');
    const changed=new Set();
    for (const update of row.updates) {
        assert.ok(Array.isArray(update) && update.length===2,name+' malformed update');
        const [field,value]=update;
        assert.ok(typeof field==='string' && Object.hasOwn(after,field),name+' unexpected update '+field);
        assert.deepEqual(value,after[field],name+' transient '+field);
        changed.add(field);
    }
    return changed;
}

function verifyFrameClear(row,id) {
    assert.ok(row && row.id===id,'wrong frame remainder owner');
    const after={main:null,off:null,display:packetItem(frame),rotation:1};
    assert.ok(verifyUpdates(row,after,'clear frame remainder').has('main'),'missing two-item remainder clear');
}

function verifyClear(row,id,field) {
    assert.equal(row.id,id);
    assert.equal(row.field,field);
    const after=field==='head'?{main:packetItem(pumpkin,2),off:null,head:null}:
        {main:null,off:null,head:packetItem(pumpkin)};
    assert.ok(verifyUpdates(row,after,'clear pumpkin '+field).has(field),'missing clear for '+field);
}

function verifyUse(row,step,id) {
    const {name,f,phase,action}=step;
    assert.equal(row.name,name);
    assert.deepEqual(row.packet,use(f,id),name+' request');
    assert.deepEqual(row.before,view(step,false),name+' initial client state');
    const changed=verifyUpdates(row,view(step,true),name);
    // Neither target mutates its equipment on the client. A veto may be silent.
    if (phase==='allow') {
        assert.ok(changed.has(rotating(action)?'rotation':precise(f)?'head':'display'),name+' target update');
        // Creative copies one item. A hand refresh, if present, must still show both.
        if (!rotating(action) && action!=='creative') assert.ok(changed.has(f.hand?'off':'main'),name+' hand update');
    }
}

const callbackFailure=/(?:AssertionError: (?:Entity use |Writable interaction snapshot|Interaction snapshot survived)|Native entity use failed|SOIL_ENTITY_USE_FORGE \S+ FAILED)[^\r\n]{0,200}/;

function verifySpawn(spawn,f) {
    // The hanging entity spawn packet carries integer tile coordinates.
    assert.ok(Number.isSafeInteger(spawn.id) && spawn.id>0);
    assert.deepEqual(spawn,{id:spawn.id,uuid:uuid(f),type:f.typeId,
        at:precise(f)?point(f):[8,83,11],data:precise(f)?0:2});
}

function verifyInitialization(row,f,id) {
    const label=f.kind+' initialization';
    assert.ok(row && Array.isArray(row.updates),label+' missing updates');
    assert.equal(row.id,id,label+' target');
    assert.ok(Number.isSafeInteger(row.seedAt) && row.seedAt>=0 && row.seedAt<row.updates.length,
        label+' missing seed boundary');
    const hand=f.hand?'off':'main',expected=view(steps.find(step=>step.f===f),false);
    let seeded=false;
    for (const [i,update] of row.updates.entries()) {
        assert.ok(Array.isArray(update) && update.length===2,label+' malformed update');
        const [field,value]=update;
        assert.ok(typeof field==='string' && Object.hasOwn(expected,field),label+' unexpected update '+field);
        if (field===hand) {
            // An empty inventory refresh can precede the first seeded stack.
            if (!seeded && value===null) continue;
            assert.ok(i>=row.seedAt,label+' hand changed before seeding');
            seeded=true;
        }
        assert.deepEqual(value,expected[field],label+' transient '+field);
    }
    assert.ok(seeded,label+' missing hand update');
}

export function verifyEntityUse(proof,log) {
    assert.doesNotMatch(log,callbackFailure);
    for (const key of ['failedAt','firstFailure','recovery']) assert.ok(!Object.hasOwn(proof,key),key);
    assert.deepEqual(forge(log+'\n'),upstream);
    assert.deepEqual(proof.forge,upstream);
    assert.ok(Array.isArray(proof.heldSlots),'missing held_item_slot history');
    for (const slot of proof.heldSlots) assert.equal(slot,0,'entity use changed the client hotbar slot');
    const ids=proof.spawns.map(p=>p.id);
    assert.ok(ids.length===fixtures.length && new Set(ids).size===ids.length);
    assert.ok(Array.isArray(proof.initializations) && proof.initializations.length===fixtures.length);
    for (const [i,f] of fixtures.entries()) {
        verifySpawn(proof.spawns[i],f);
        verifyInitialization(proof.initializations[i],f,ids[i]);
    }
    // Derive the Bukkit IDs from the independently captured client spawns on every replay.
    const expected=['ready',...steps.flatMap(step=>stepEvents(step,ids[fixtures.indexOf(step.f)])),'verified','cleanup'];
    assert.deepEqual(events(log+'\n'),expected,'entity callbacks in the server log');
    assert.deepEqual(proof.events,expected,'recorded entity callbacks');
    const offsets=new Map([...(log+'\n').matchAll(bukkitLine)].map(m=>[m[1],m.index]));
    const nested=[...(log+'\n').matchAll(nestedLine)];
    assert.deepEqual(nested.map(m=>m[1]),['BLOCKED']);
    assert.ok(offsets.get('armed glowturn guard')<nested[0].index && nested[0].index<offsets.get('checked glowturn guard'),
        'nested rotation outside the frame-only guard');
    for (const line of (log+'\n').matchAll(forgeLine)) {
        const name=line[1].split(' ')[0]+' forge';
        assert.ok(offsets.get('armed '+name)<line.index && line.index<offsets.get('checked '+name),
            'Forge cancellation outside its own packet '+name);
    }
    assert.deepEqual(proof.removed,ids);
    assert.deepEqual(proof.removedAfter,removalSteps,'targets must survive until their final checked action');
    const id=ids[fixtures.indexOf(armorStand)];
    assert.deepEqual(proof.locks,[{id,from:0,to:headLock},{id,from:headLock,to:0}]);
    assert.equal(proof.uses.length,steps.length);
    for (const [i,step] of steps.entries()) verifyUse(proof.uses[i],step,ids[fixtures.indexOf(step.f)]);
    verifyFrameClear(proof.frameClear,ids[fixtures.indexOf(frame)]);
    assert.equal(proof.clears.length,2);
    for (const [i,field] of ['head','main'].entries())
        verifyClear(proof.clears[i],ids[fixtures.indexOf(pumpkin)],field);
    assert.deepEqual(proof.restoredClient,{main:null,off:null},'client inventory after restoration');
    assert.equal(proof.restored,true);
}

const stand='8.5 82 10.5',floor='8 81 10',wall='8 83 12';
const space=['8 82 10','8 83 10','8 82 11','8 83 11'].map(p=>'if block '+p+' air ').join('');
const area='x=6,y=-64,z=8,dx=4,dy=150,dz=6';
const noDrops='unless entity @e[type=minecraft:item,'+area+'] ';
const site='x=7,y=81,z=9,dx=2,dy=3,dz=4';
const noPlayers='unless entity @a['+site+'] ';
const vacant='unless entity @e[type=!minecraft:player,'+site+'] '+
    fixtures.map(f=>'unless entity '+uuid(f)+' unless entity @e[tag='+tag(f)+'] ').join('');
const empty='unless data entity SoilTester Inventory[0] ';
const player=(pos,mode)=>'positioned '+pos+' if entity @a[name=SoilTester,gamemode='+mode+
    ',distance=..0.05,nbt={SelectedItemSlot:0,abilities:{flying:0b}}] unless entity @a[name=!SoilTester] ';
const arena='if block '+floor+' bedrock if block '+wall+' bedrock '+space+noDrops;
const ready=player(stand,'survival')+arena,creative=player(stand,'creative')+arena;
const tile='TileX:8,TileY:83,TileZ:11,Facing:2b';
// ArmorStand.swapItem tests 1 << (HEAD.getFilterFlag() + 8) for removal.
// HEAD has filter flag 4 and network equipment slot 5 in 1.20.1.
const headLock=4096;
const slot=f=>f.hand?'weapon.offhand':'hotbar.0';
const loaded=(f,n=1)=>'if data entity SoilTester Inventory[{Slot:'+(f.hand?-106:0)+'b,'+stack(f,n)+'}] '+
    'unless data entity SoilTester Inventory[1] unless data entity SoilTester Inventory[0].ForgeCaps ';
function selector(f) {
    const [x,y,z]=point(f);
    return '@e[type=minecraft:'+f.type+',tag='+tag(f)+',x='+x+',y='+y+',z='+z+',distance=..0.01,'+
        'nbt={'+identity(f)+','+(precise(f)?'NoGravity:1b':tile)+'},limit=1]';
}
// Both the assertion and removal inspect the actual stack in the original entity.
// Leave an unrecognized stack (including equipment in any other slot) untouched.
function contents(f,full,turn,disabled=0) {
    const as='as '+selector(f)+' unless data entity @s Tags[1] unless data entity @s Passengers[0] ';
    if (!precise(f)) return as+(full?'if data entity @s {Item:{'+stack(f)+'}'+
        (turn==null?'':',ItemRotation:'+turn+'b')+'} '+
        'unless data entity @s Item.ForgeCaps ':'unless data entity @s Item ');
    return as+'if data entity @s {DisabledSlots:'+disabled+'} unless data entity @s HandItems[].id '+
        [0,1,2].map(i=>'unless data entity @s ArmorItems['+i+'].id ').join('')+
        (full?'if data entity @s ArmorItems[3].id if data entity @s {ArmorItems:[{'+stack(f)+'}]} '+
            'unless data entity @s ArmorItems[3].ForgeCaps ':
            'unless data entity @s ArmorItems[3].id ');
}
function state(step,after) {
    const n=handCount(step,after);
    return (step.action==='creative'?creative:ready)+(n?loaded(step.f,n):empty)+
        contents(step.f,placed(step,after),rotation(step,after),step.phase==='locked'?headLock:0);
}

export async function exerciseEntityUse(context) {
    // Include the initial fence and restoration, even when no entity request is active.
    const heldSlots=[];
    const selected=p=>heldSlots.push(p.slot);
    context.bot.on('held_item_slot',selected);
    try {
        context.bot.write('held_item_slot',{slotId:0});
        return await runEntityUse(context,heldSlots);
    }
    finally { context.bot.removeListener('held_item_slot',selected); }
}

async function runEntityUse({bot,say,send,chat,until,positions,log},heldSlots) {
    const previous=positions.at(-1);
    assert.ok(previous && !(previous.flags&7),'absolute entity probe origin');
    const origin=[previous.x,previous.y,previous.z].map(n=>n.toFixed(8)).join(' ');
    const angles=positions.reduce(([yaw,pitch],p)=>[(p.flags&8?yaw:0)+p.yaw,(p.flags&16?pitch:0)+p.pitch],[0,0]);
    const storage='storage soilcheck:proof ',run='entityUse_'+process.pid+'_'+Date.now().toString(36);
    const confirmed=key=>'if data '+storage+'{'+run+':{'+key+':1b}} ';
    const away='positioned '+origin+' if entity @a[name=SoilTester,gamemode=creative,distance=..0.05] '+noPlayers+vacant;
    const restored=player(origin,'creative')+empty+'if block '+floor+' air if block '+wall+' air '+space+
        noPlayers+vacant+noDrops;
    const clean=restored+'unless data '+storage+run+' ';
    // A block or entity found after a failed command need not belong to this run.
    function record(key,conditions,action) {
        const path=storage+run+'.'+key;
        say('execute '+conditions+'unless data '+path+' store success '+path+' byte 1 run '+action);
    }
    let inspection=0;
    function exactStack(f,conditions,hand=false) {
        // loaded/contents match all required typed values, but NBT predicates allow extra keys.
        // Both compounds have only scalar leaves apart from tag. Count their keys on the
        // server without modifying the stack or intentionally failing a data modify command.
        const source=hand?'entity SoilTester Inventory[0]':'entity @s '+(precise(f)?'ArmorItems[3]':'Item');
        const key='inspect'+(++inspection);
        const read='execute '+conditions+'store result '+storage+run+'.'+key+'.';
        say(read+'fields int 1 run data get '+source);
        say(read+'tags int 1 run data get '+source+'.tag');
        // id, Count, tag and (only in player inventory) Slot. Only the helmet has Damage.
        const shape='{fields:'+(hand?4:3)+',tags:'+(f===armorStand?2:1)+'}';
        return conditions+'unless data '+source+'.ForgeData if data '+storage+'{'+run+':{'+key+':'+shape+'}} ';
    }
    const proof={spawns:[],initializations:[],removed:[],removedAfter:[],locks:[],uses:[],clears:[],heldSlots,restored:false};
    const failures=[];
    const logStart=log().length;
    let current,active,armed=false,cleaning=false,stage='pristine';
    function wait(fn,label) {
        stage=label;
        return until(()=>{
            if (!cleaning) {
                const failure=log().slice(logStart).match(callbackFailure);
                if (failure) {
                    proof.firstFailure=failure[0];
                    throw Error(proof.firstFailure);
                }
            }
            return fn();
        },'entity use '+label,12000,false);
    }
    async function fence(label,conditions) {
        const from=chat.length,text='SoilEntity '+label;
        say('execute '+conditions+'run tellraw SoilTester '+JSON.stringify({text}));
        await wait(()=>chat.slice(from).some(p=>!p.overlay && p.text===text),label);
    }
    async function command(action,line) {
        await send('soilhello entityprobe '+action);
        await wait(()=>events(log()).includes(line),line);
    }
    async function move(pos,[yaw,pitch]) {
        const from=positions.length,[x,y,z]=pos.split(' ').map(Number);
        say('tp SoilTester '+pos+' '+yaw.toFixed(6)+' '+pitch.toFixed(6));
        await wait(()=>positions.slice(from).some(p=>!(p.flags&31) && Math.hypot(p.x-x,p.y-y,p.z-z)<0.01 &&
            Math.abs(p.pitch-pitch)<0.02 &&
            Math.abs(((p.yaw-yaw)%360+540)%360-180)<0.02),'arrival '+pos);
    }
    const client={main:null,off:null};
    const item=s=>typeof s?.present!=='boolean'?'invalid slot':s.present?[s.itemId,s.itemCount,s.nbtData?.value??null]:null;
    function update(field,value) {
        client[field]=value;
        if (current) current.updates.push([field,value]);
    }
    const handlers={
        spawn_entity:p=>{
            if (!fixtures.some(f=>p.objectUUID===uuid(f))) return;
            const spawn={id:p.entityId,uuid:p.objectUUID,type:p.type,at:[p.x,p.y,p.z],data:p.objectData};
            proof.spawns.push(spawn);
            if (active && spawn.uuid===uuid(active.f)) active.id=spawn.id;
        },
        entity_destroy:p=>{
            for (const id of p.entityIds) if (proof.spawns.some(s=>s.id===id)) {
                proof.removed.push(id);
                proof.removedAfter.push(active?.id===id ? active.removingAfter??null : null);
            }
        },
        entity_metadata:p=>{
            if (!active || p.entityId!==active.id || precise(active.f)) return;
            for (const {key,type,value} of p.metadata) {
                if (key===8 && type!=='item_stack' || key===9 && type!=='int') update('unexpected metadata',type);
                if (key===8) update('display',item(value));
                if (key===9) update('rotation',value);
            }
        },
        entity_equipment:p=>{
            if (!active || p.entityId!==active.id) return;
            for (const e of p.equipments) {
                if (e.slot===5 && precise(active.f)) update('head',item(e.item));
                else if (!Number.isInteger(e.slot) || e.slot<0 || e.slot>5 || item(e.item)!==null)
                    update('unexpected equipment',e.slot);
            }
        },
        window_items:p=>{
            if (p.windowId!==0 || p.items.length!==46) return update('unexpected inventory',true);
            update('main',item(p.items[36]));
            update('off',item(p.items[45]));
            if (item(p.carriedItem)!==null || p.items.some((s,i)=>i!==36 && i!==45 && item(s)!==null))
                update('unexpected inventory',true);
        },
        set_slot:p=>{
            const raw=p.windowId===-2?({0:36,40:45})[p.slot]:p.windowId===0?p.slot:undefined;
            if (raw===36 || raw===45) update(raw===36?'main':'off',item(p.item));
            else if (![-2,-1,0].includes(p.windowId) || item(p.item)!==null) update('unexpected inventory',true);
        }
    };
    async function spawn(f) {
        await fence('clear '+f.kind,ready+vacant+empty);
        assert.deepEqual(client,{main:null,off:null},f.kind+' client before spawn');
        current={updates:[]};
        proof.initializations.push(current);
        active={f,initialization:current};
        if (precise(f)) client.head=null;
        else { client.display=null;client.rotation=0; }
        const pos=point(f),nbt=identity(f)+',Tags:["'+tag(f)+'"],Pos:['+pos.map(n=>n+'d').join(',')+'],'+
            (precise(f)?'NoGravity:1b':tile);
        record(f.kind,ready+vacant+empty,'summon minecraft:'+f.type+' '+pos.join(' ')+' {'+nbt+'}');
        await fence('summoned '+f.kind,confirmed(f.kind)+ready+empty+contents(f,false,0));
        await wait(()=>active.id>0,'spawn '+f.kind);
        verifySpawn(proof.spawns.at(-1),f);
        current.id=active.id;
        current.seedAt=current.updates.length;
        const count=f===frame?3:f===pumpkin?2:1;
        record(f.kind+'Seed',confirmed(f.kind)+ready+empty,
            'item replace entity SoilTester '+slot(f)+' with minecraft:'+f.item+data(f)+' '+count);
        await fence('seeded '+f.kind,confirmed(f.kind+'Seed')+ready+loaded(f,count));
        await wait(()=>client[f.hand?'off':'main']!==null,'seed '+f.kind);
    }
    async function clearFrameRemainder(step) {
        const owned=confirmed('frame')+confirmed('frameSeed');
        assert.deepEqual(client,view(step,true),'wrong diamond split before cleanup');
        current=proof.frameClear={id:active.id,updates:[]};
        const split=exactStack(frame,owned+state(step,true));
        record('frameCleared',exactStack(frame,split,true),
            'item replace entity SoilTester hotbar.0 with minecraft:air');
        await fence('cleared frame remainder',owned+confirmed('frameCleared')+ready+empty+contents(frame,true,1));
        await wait(()=>client.main===null,'clear frame remainder');
        current.after={...client};
        verifyFrameClear(current,active.id);
    }
    async function clearPumpkin(step) {
        const copy=step.action==='creative',field=copy?'head':'main',key=copy?'copyCleared':'handCleared';
        const owned=confirmed(pumpkin.kind)+confirmed(pumpkin.kind+'Seed');
        const after=copy?creative+loaded(pumpkin,2)+contents(pumpkin,false,0):
            ready+empty+contents(pumpkin,true,0);
        // Keep these explicit fixture writes separate from the two native transfers.
        assert.deepEqual(client,view(step,true),'unexpected pumpkin before cleanup');
        current={id:active.id,field,updates:[]};
        proof.clears.push(current);
        record(key,exactStack(pumpkin,owned+state(step,true),!copy),copy?'item replace entity @s armor.head with minecraft:air':
            'item replace entity SoilTester hotbar.0 with minecraft:air');
        await fence('cleared pumpkin '+field,owned+confirmed(key)+after);
        await wait(()=>client[field]===null,'clear pumpkin '+field);
        current.after={...client};
        verifyClear(current,active.id,field);
        if (copy) say('execute '+owned+confirmed(key)+after+'run gamemode survival SoilTester');
        else {
            await remove(pumpkin);
            current=undefined;
        }
    }
    async function setHeadLock(to) {
        const {f,id}=active,from=to===0?headLock:0;
        assert.ok(f===armorStand && id>0 && !proof.removed.includes(id),'missing original armor stand');
        assert.deepEqual(client.head,packetItem(f),'head lock requires the original helmet');
        const owned=mask=>confirmed(f.kind)+ready+empty+contents(f,true,0,mask);
        // Keep the UUID, position, equipment and old lock checks on the write itself.
        if (to===headLock) {
            active.lockPending=true;
            record('lock',owned(from),'data merge entity @s {DisabledSlots:'+to+'}');
        } else say('execute '+confirmed('lock')+owned(from)+'run data merge entity @s {DisabledSlots:0}');
        await fence(to===0?'head unlocked':'head locked',confirmed('lock')+owned(to));
        active.lockPending=to!==0;
        proof.locks.push({id,from,to});
    }
    async function remove(f,failed=false) {
        const ours=confirmed(f.kind);
        if (!failed) {
            assert.ok(active.f===f && !proof.removed.includes(active.id),f.kind+' vanished before removal');
            assert.equal(proof.uses.at(-1).name,removalSteps[fixtures.indexOf(f)],f.kind+' premature removal');
            active.removingAfter=proof.uses.at(-1).name;
        }
        if (failed && f===frame) {
            // Preserve an unexpected total, including a duplicated diamond in the frame.
            const seeded=ours+confirmed('frameSeed')+noDrops;
            const pending=seeded+'unless data '+storage+'{'+run+':{frameCleared:1b}} ';
            const clear='item replace entity SoilTester hotbar.0 with minecraft:air';
            record('frameRecovered',exactStack(f,pending+loaded(f,3)+contents(f,false,null),true),clear);
            record('frameRecovered',exactStack(f,pending+loaded(f,3)+vacant,true),clear);
            const split=exactStack(f,pending+loaded(f,2)+contents(f,true,null));
            record('frameRecoveredSplit',exactStack(f,split,true),clear);
            const unseeded=ours+'unless data '+storage+'{'+run+':{frameSeed:1b}} ';
            for (const guard of [unseeded,seeded+confirmed('frameRecovered')])
                say('execute '+guard+empty+contents(f,false,null)+'run kill @s');
            for (const key of ['frameCleared','frameRecoveredSplit'])
                say('execute '+exactStack(f,seeded+confirmed(key)+empty+contents(f,true,null))+'run kill @s');
        } else if (failed) {
            // Restore our lock even if the player now holds an unrelated stack.
            if (active.lockPending)
                say('execute '+ours+confirmed('lock')+'as '+selector(f)+' unless data entity @s Tags[1] '+
                    'unless data entity @s Passengers[0] if data entity @s {DisabledSlots:'+headLock+
                    '} run data merge entity @s {DisabledSlots:0}');
            // Packet loss can leave the client one transfer behind.
            for (const n of (f===pumpkin?[1,2]:[1])) {
                const owned=ours+confirmed(f.kind+'Seed')+loaded(f,n);
                say('execute '+exactStack(f,owned,true)+
                    'run item replace entity SoilTester '+slot(f)+' with minecraft:air');
            }
            say('execute '+ours+contents(f,false,null)+'run kill @s');
        }
        if (!failed || f!==frame) {
            const target=ours+confirmed(f.kind+'Seed')+(f===frame?confirmed('frameCleared')+ready+empty:'')+
                contents(f,true,failed?null:precise(f)?0:1);
            say('execute '+exactStack(f,target)+'run kill @s');
        }
        await fence('removed '+f.kind,empty+vacant+noDrops);
        if (active.id) await wait(()=>proof.removed.includes(active.id),'despawn '+f.kind);
        if (precise(f)) delete client.head;
        else { delete client.display;delete client.rotation; }
        active=undefined;
    }
    try { await fence('pristine',clean); }
    catch (error) { error.entityUseEvidence={...proof,failedAt:stage};throw error; }
    for (const [key,fn] of Object.entries(handlers)) bot.on(key,fn);
    try {
        for (const [key,pos] of [['floor',floor],['wall',wall]]) {
            record(key,away+'if block '+pos+' air ','setblock '+pos+' bedrock keep');
            await fence('placed '+key,confirmed(key)+'if block '+pos+' bedrock ');
        }
        await move(stand,[0,0]);
        say('gamemode survival SoilTester');
        await fence('ready',ready+vacant+empty);
        armed=true;
        await command('setup','ready');
        const expected=['ready'];
        let modCount=0;
        for (const step of steps) {
            const {f,name,phase,action}=step;
            if (phase==='forge') await spawn(f);
            if (action==='creative' && phase==='guard') {
                await spawn(pumpkin);
                say('execute '+confirmed(f.kind)+confirmed(f.kind+'Seed')+ready+loaded(f,2)+
                    contents(f,false,0)+'run gamemode creative SoilTester');
            }
            if (phase==='locked') await setHeadLock(headLock);
            await fence('before '+name,state(step,false));
            await command(name,'armed '+name);
            const lines=stepEvents(step,active.id);
            assert.deepEqual(client,view(step,false),name+' client before');
            assert.deepEqual(forge(log()),upstream.slice(0,modCount),name+' unexpected Forge callback before send');
            if (current===active.initialization) verifyInitialization(current,f,active.id);
            current={name,packet:use(f,active.id),before:{...client},updates:[]};
            proof.uses.push(current);
            bot.write('use_entity',current.packet);
            if (phase==='forge') {
                modCount++;
                await wait(()=>forge(log()).length>=modCount,'Forge '+name);
            } else {
                const callbacks=expected.concat(lines.slice(0,-1));
                await wait(()=>events(log()).length>=callbacks.length,callbacks.at(-1));
                assert.deepEqual(events(log()),callbacks,name+' Bukkit target and callback order');
            }
            // Entity use has no sequence ACK. This next player command follows the
            // actual packet on the same connection, including a Forge PASS veto.
            await command('check','checked '+name);
            await fence('after '+name,state(step,true));
            expected.push(...lines);
            assert.deepEqual(events(log()),expected);
            assert.deepEqual(forge(log()),upstream.slice(0,modCount));
            if (phase==='allow') await wait(()=>rotating(action)?client.rotation===1:
                (client[precise(f)?'head':'display']!==null)===placed(step,true) &&
                (client[f.hand?'off':'main']?.[1]??0)===handCount(step,true),'visible '+name);
            assert.ok(!proof.removed.includes(active.id),name+' target disappeared');
            current.after={...client};
            verifyUse(current,step,active.id);
            if (phase==='locked') await setHeadLock(0);
            if (phase==='allow' && action==='rotate') await clearFrameRemainder(step);
            if (phase==='allow' && f===pumpkin) await clearPumpkin(step);
            // Late corrections belong to this action until the next request or despawn.
            if (phase==='allow' && (rotating(action) || action==='rewear')) {
                await remove(f);
                current=undefined;
            }
        }
        await fence('complete',ready+vacant+empty);
        await command('verify','verified');
        assert.deepEqual(client,{main:null,off:null},'unexpected late item update');
    } catch (error) { failures.push(error);proof.failedAt=stage;proof.client={...client}; }
    finally {
        cleaning=true;
        current=undefined;
        try { if (armed) await command('cleanup','cleanup'); }
        catch (error) { failures.push(error); }
        try { if (active) await remove(active.f,true); }
        catch (error) { failures.push(error); }
        try {
            say('gamemode creative SoilTester');
            await move(origin,angles);
            await fence('returned',away);
            for (const [key,pos] of [['wall',wall],['floor',floor]])
                say('execute '+away+confirmed(key)+'if block '+pos+' bedrock run setblock '+pos+' air');
            await fence('site restored',restored);
            say('execute '+restored+'if data '+storage+run+' run data remove '+storage+run);
            await fence('restored',clean);
            proof.restored=true;
        } catch (error) { proof.recovery=run;failures.push(error); }
        proof.restoredClient={...client};
        for (const [key,fn] of Object.entries(handlers)) bot.removeListener(key,fn);
    }
    proof.events=events(log());
    proof.forge=forge(log());
    try {
        if (failures.length>1) throw new AggregateError(failures,'Entity use and cleanup failed: '+failures.map(String).join(', '),
            {cause:failures[0]});
        if (failures.length) throw failures[0];
        verifyEntityUse(proof,log());
        return proof;
    } catch (error) { error.entityUseEvidence=proof;throw error; }
}

import assert from 'node:assert/strict';

// The locked 1.20.1 protocol uses the 1.20 item and block-state tables.
const bucket=868,emerald=765;
const basins=[
    {fluid:'water',x:8,hand:0,slot:0,raw:36,item:869,source:80,
        fill:['deny','edit','meta','hands','allow'],empty:['deny','edit','allow']},
    {fluid:'lava',x:12,hand:1,slot:-106,raw:45,item:870,source:96,
        fill:['deny','allow'],empty:['deny','allow']}
];
const target=b=>b.x+' 73 11';
const stand=b=>(b.x+0.5)+' 74 10.5';
const stone=basins.flatMap(({x})=>[x+' 72 11',(x-1)+' 73 11',(x+1)+' 73 11',x+' 73 10',x+' 73 12']);
const clear=basins.flatMap(({x})=>[x+' 74 10',x+' 75 10',x+' 74 11',x+' 75 11']);
const blocks=(positions,id)=>positions.map(pos=>'if block '+pos+' '+id+' ').join('');
const pristine=blocks([...stone,...basins.map(target),...clear],'air');
const area='type=minecraft:item,x=6,y=-64,z=9,dx=8,dy=144,dz=4';
const noDrops='unless entity @e['+area+'] ';
const steps=basins.flatMap(b=>['fill','empty'].flatMap(action=>b[action].map(phase=>({
    b,name:action+' '+b.fluid+' '+phase,before:action==='empty',moved:phase==='hands',
    after:phase==='allow' ? action==='fill' : action==='empty',blocked:phase!=='allow'
}))));
const expected=['ready',...steps.flatMap(({name})=>['armed '+name,'seen '+name,'checked '+name]),
    'verified','cleanup'];
const events=log=>[...log.matchAll(/^INFO: WITNESS bucketprobe ([^\r\n]+)\r?\n/gm)].map(m=>m[1]);

function state(b,full,moved=false) {
    const slots=moved ? [[0,'emerald'],[-106,'bucket']] : [[b.slot,full ? b.fluid+'_bucket' : 'bucket']];
    return 'positioned '+stand(b)+' if entity @a[name=SoilTester,distance=..0.05,gamemode=survival,'+
        'nbt={SelectedItemSlot:0},x_rotation=66.9..67.1,y_rotation=-0.1..0.1] '+
        slots.map(([slot,id])=>'if data entity SoilTester Inventory[{Slot:'+slot+'b,id:"minecraft:'+id+'",Count:1b}] ').join('')+
        'unless data entity SoilTester Inventory['+slots.length+'] unless data entity SoilTester Inventory[].tag '+
        blocks(stone,'stone')+blocks(clear,'air')+
        basins.map(other=>blocks([target(other)],other===b && full ? 'air' : other.fluid+'[level=0]')).join('')+noDrops;
}

function verifyUse(row,{b,name,after,blocked,moved}) {
    assert.equal(row.name,name);
    assert.equal(row.hand,b.hand,name);
    assert.ok(Number.isSafeInteger(row.sequence) && row.sequence>0,name+' sequence');
    const item=after ? b.item : bucket,block=after ? 0 : b.source;
    const hands=moved ? [[36,emerald,1],[45,bucket,1]] : [[b.raw,item,1]];
    const frames=row.frames;
    assert.deepEqual(frames.filter(f=>f[0]==='ack'),[['ack',row.sequence]],name+' acknowledgement');
    let updated=false;
    for (const frame of frames) {
        switch (frame[0]) {
            case 'inventory':
                assert.deepEqual(frame,['inventory',46,false,hands],name+' player menu');
                updated=true;
                break;
            case 'slot':
                assert.ok(frame[1]===36 || frame[1]===45,name+' hand slot');
                assert.deepEqual(frame.slice(1),hands.find(([raw])=>raw===frame[1]) ?? [frame[1]],name+' hand');
                if (frame[1]===b.raw) updated=true;
                break;
            case 'block': assert.deepEqual(frame,['block',block],name+' target state');break;
            case 'ack': break;
            default: assert.fail(name+' unexpected packet '+frame[0]);
        }
    }
    assert.ok(updated,name+' missing hand update');
    const correction=frames.findIndex(f=>f[0]==='block');
    assert.ok(correction>=0,name+' missing target block update');
    if (blocked) {
        assert.ok(frames.some(f=>f[0]==='inventory'),name+' missing inventory repair');
        assert.ok(correction<frames.findIndex(f=>f[0]==='ack'),name+' block repair before ack');
    }
}

export function verifyBucket(proof,log) {
    assert.doesNotMatch(log,/AssertionError: Bucket probe /);
    assert.deepEqual(events(log+'\n'),expected);
    assert.deepEqual(proof.events,expected);
    assert.equal(proof.uses.length,steps.length);
    for (const [i,step] of steps.entries()) {
        verifyUse(proof.uses[i],step);
        if (i) assert.equal(proof.uses[i].sequence,proof.uses[i-1].sequence+1);
    }
    assert.equal(proof.restored,true);
}

export async function exerciseBucket({bot,say,send,chat,until,positions,nextSequence,log}) {
    const previous=positions.at(-1);
    assert.ok(previous && !(previous.flags&7),'absolute bucket origin');
    const origin=[previous.x,previous.y,previous.z].map(n=>n.toFixed(8)).join(' ');
    const rotation=positions.reduce(([yaw,pitch],p)=>[(p.flags&8 ? yaw : 0)+p.yaw,
        (p.flags&16 ? pitch : 0)+p.pitch],[0,0]).map(n=>n.toFixed(6)).join(' ');
    const clean='positioned '+origin+' if entity @a[name=SoilTester,distance=..0.05,gamemode=creative,'+
        'nbt={SelectedItemSlot:0}] unless data entity SoilTester Inventory[0] '+pristine+noDrops;
    const wait=(fn,label)=>until(fn,'bucket '+label,12000,false);
    const witness=line=>wait(()=>events(log()).includes(line),line);
    async function command(action,line) {
        await send('soilhello bucketprobe '+action);
        await witness(line);
    }
    async function move(pos,view) {
        const start=positions.length,[x,y,z]=pos.split(' ').map(Number);
        say('tp SoilTester '+pos+' '+view);
        await wait(()=>positions.slice(start).some(p=>!(p.flags&7) && Math.hypot(p.x-x,p.y-y,p.z-z)<0.01),
            'arrival '+pos);
    }
    async function fence(label,conditions) {
        // Reading the tellraw on the same connection also drains prior slot and block packets.
        const start=chat.length,text='SoilBucket '+label;
        say('execute '+conditions+'run tellraw SoilTester '+JSON.stringify({text}));
        await wait(()=>chat.slice(start).some(p=>!p.overlay && p.text===text),label);
    }

    const uses=[],failures=[];
    let current,armed=false;
    const stack=(raw,s)=>s.present ? [raw,s.itemId,s.itemCount,...(s.nbtData ? ['tagged'] : [])] : [raw];
    const handlers={
        window_items:p=>{
            if (!current || p.windowId!==0) return;
            const occupied=p.items.flatMap((s,i)=>s.present ? [stack(i,s)] : []);
            current.frames.push(['inventory',p.items.length,p.carriedItem.present,occupied]);
        },
        set_slot:p=>{
            if (!current) return;
            const raw=p.windowId===-2 ? ({0:36,40:45})[p.slot] : p.windowId===0 ? p.slot : undefined;
            if (raw===36 || raw===45) current.frames.push(['slot',...stack(raw,p.item)]);
        },
        block_change:p=>{
            if (current && p.location.x===basins[current.hand].x && p.location.y===73 && p.location.z===11)
                current.frames.push(['block',p.type]);
        },
        multi_block_change:p=>{
            const {x,y,z}=p.chunkCoordinates;
            if (!current || x!==0 || y!==4 || z!==0) return;
            // Section-relative coordinates are packed X/Z/Y below the block state.
            const local=(basins[current.hand].x<<8)|(11<<4)|(73&15);
            for (const record of p.records)
                if ((record&4095)===local) current.frames.push(['block',record>>>12]);
        },
        acknowledge_player_digging:p=>{if (current) current.frames.push(['ack',p.sequenceId]);}
    };
    await fence('pristine',clean);
    for (const [name,handler] of Object.entries(handlers)) bot.on(name,handler);
    try {
        // A stone floor and four solid sides contain each source before any fluid tick.
        for (const pos of stone) say('setblock '+pos+' stone keep');
        for (const b of basins) say('setblock '+target(b)+' '+b.fluid+'[level=0] keep');
        // From the north rim the ray clears the edge, hits the surface on fill
        // and reaches the upper face of the stone floor on empty.
        await move(stand(basins[0]),'0 67');
        say('gamemode survival SoilTester');
        say('item replace entity SoilTester hotbar.0 with minecraft:bucket 1');
        await fence('seeded',state(basins[0],false));
        armed=true;
        await command('setup','ready');
        for (const [i,step] of steps.entries()) {
            const {b,name,before,after,moved}=step;
            if (i && b!==steps[i-1].b) {
                say('item replace entity SoilTester hotbar.0 with minecraft:air');
                say('item replace entity SoilTester weapon.offhand with minecraft:bucket 1');
                await move(stand(b),'0 67');
            }
            // Each empty action reuses the bucket produced by the successful fill.
            await fence('before '+name,state(b,before));
            await command(name,'armed '+name);
            const sequence=nextSequence();
            const row={name,hand:b.hand,sequence,frames:[]};
            current=row;
            bot.write('use_item',{hand:b.hand,sequence});
            await witness('seen '+name);
            await wait(()=>row.frames.some(f=>f[0]==='ack' && f[1]===sequence),'ack '+name);
            if (!step.blocked) await wait(()=>row.frames.some(f=>f[0]==='block'),'target update '+name);
            if (moved) {
                // Check the listener's two items before the check command moves the bucket back.
                await fence('listener hands',state(b,after,true));
                current=undefined;
            }
            await command('check','checked '+name);
            await fence('after '+name,state(b,after));
            assert.deepEqual(events(log()),expected.slice(0,1+3*(i+1)));
            verifyUse(row,step);
            uses.push(row);
            current=undefined;
        }
        await command('verify','verified');
        await fence('verified',state(basins[1],false));
    } catch (error) { failures.push(error); }
    finally {
        for (const [name,handler] of Object.entries(handlers)) bot.removeListener(name,handler);
        try { if (armed) await command('cleanup','cleanup'); }
        catch (error) { failures.push(error); }
        try {
            say('gamemode creative SoilTester');
            if (failures.length) {
                // No drops or inventory existed here before setup. Clean only
                // the fixture's buckets and the deliberately rejected edit.
                for (const id of ['bucket','water_bucket','lava_bucket','emerald']) {
                    const dropped='@e['+area+',nbt={Item:{id:"minecraft:'+id+'"}}]';
                    say('execute if entity '+dropped+' run kill '+dropped);
                    say('execute if data entity SoilTester Inventory[{id:"minecraft:'+id+'"}] run clear SoilTester '+id);
                }
            } else say('execute if data entity SoilTester Inventory[{Slot:-106b,id:"minecraft:bucket",Count:1b}] '+
                'run item replace entity SoilTester weapon.offhand with minecraft:air');
            // Drain both cells before removing any walls, including on a failed assertion.
            for (const b of basins) for (const fluid of ['water','lava'])
                say('execute if block '+target(b)+' '+fluid+' run setblock '+target(b)+' air');
            try { await move(origin,rotation); }
            finally { for (const pos of stone) say('execute if block '+pos+' stone run setblock '+pos+' air'); }
            await fence('restored',clean);
        } catch (error) { failures.push(error); }
    }
    if (failures.length>1) throw new AggregateError(failures,'Bucket probe and cleanup failed: '+
        failures.map(String).join(', '),{cause:failures[0]});
    if (failures.length) throw failures[0];
    const proof={events:events(log()),uses,restored:true};
    verifyBucket(proof,log());
    return proof;
}

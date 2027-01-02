import assert from 'node:assert/strict';

const home='minecraft:overworld',nether='minecraft:the_nether';
const trips=[{from:home,world:nether,y:160,token:'dimnether'},{from:nether,world:home,y:64,token:'dimhome'}];
const events=log=>[...log.matchAll(/^INFO: WITNESS dimension commands ([^\r\n]+)\r?\n/gm)].map(m=>m[1]);
const reentryEvents=log=>[...log.matchAll(/^INFO: WITNESS dimension reentry ([^\r\n]+)\r?\n/gm)].map(m=>m[1]);
const hello=token=>'Hello SoilTester '+token+' online=1';

function roots({nodes,rootIndex}) {
    const root=nodes[rootIndex];
    assert.equal(root.flags.command_node_type,0);
    return root.children.map(index=>{
        const child=nodes[index];
        assert.equal(child.flags.command_node_type,1);
        const name=child.extraNodeData.name;
        assert.ok(typeof name==='string' && name.length>0);
        if (['help','soilhello','list'].includes(name)) assert.ok(child.flags.has_command,'non-executable '+name);
        return name;
    }).sort();
}

function verifyRound(proof,log,reentry) {
    const expected=['armed '+home],wire=['armed'];
    assert.equal(proof.trees.length,2,'expected exactly one command tree per dimension change');
    if (reentry) {
        // The outer overworld graph must match the later native return before
        // its callback deletes shellotest and transfers the player.
        expected.push('outer '+home+' '+proof.trees[1].join(' '));
        wire.push('outer');
    }
    for (const [i,{from,world}] of trips.entries()) {
        const names=proof.trees[i];
        assert.equal(new Set(names).size,names.length,'duplicate command root in '+world);
        for (const name of ['help','soilhello','shellotest','soilwelcome:soilhello'])
            assert.ok(names.includes(name),'missing '+name+' in '+world);
        for (const name of ['soilwelcome:list','soiladmincheck','soilwelcome:soiladmincheck','op','give'])
            assert.ok(!names.includes(name),'unauthorized '+name+' in '+world);
        assert.equal(names.includes('list'),world===home,'unexpected list visibility in '+world);
        // Match this world's complete input independently. Only the Nether loses a root.
        const original=world===nether ? [...names,'list'].sort() : names;
        expected.push('changed '+from+' '+world);
        wire.push('respawn '+world+' mode=1','changed '+world);
        if (reentry && i===0) {
            expected.push('teleported '+nether+' changes=1 trees=1','returned '+nether+' changes=1 trees=1');
            wire.push('teleported','returned');
        }
        expected.push('filter '+world+' '+original.join(' '));
        wire.push('filter '+world,'tree','settled '+world);
    }
    expected.push('detached '+home+' changes=2 trees='+(reentry?3:2));
    wire.push('detached','fence');
    const read=reentry ? reentryEvents : events;
    assert.deepEqual(read(log+'\n'),expected,'Bukkit dimension and command callbacks');
    assert.deepEqual(proof.events,expected);
    assert.deepEqual(proof.wire,wire,'a command tree crossed a dimension or packet boundary');
    assert.deepEqual(proof.positions,trips.map(({y})=>[7.5,y,0.5]));
    assert.deepEqual(proof.replies,trips.map(({token})=>hello(token)));
    assert.ok(proof.list.includes('commands.list.players') && proof.list.includes('SoilTester'),
        'native list unavailable on return');
}

export function verifyDimensionCommands(proof,log) {
    verifyRound(proof,log,false);
    verifyRound(proof.reentry,log,true);
    assert.deepEqual(proof.reentry.trees,proof.trees,'the callback transfer must rebuild both native trees');
    assert.deepEqual([...log.matchAll(/\[SoilCheck\/\]: (SOIL_DIMENSION_TELEPORTER_[^\r\n]+)\r?$/gm)].map(m=>m[1]),
        ['SOIL_DIMENSION_TELEPORTER_OK'],'one Forge teleporter return');
    assert.equal(proof.reentry.forgeReturn,true);
}

async function exerciseRound({bot,say,send,until,chat,log},reentry) {
    const read=reentry ? reentryEvents : events;
    const prefix=reentry ? 'SoilDimensionReentry ' : 'SoilDimension ';
    const wire=[],positions=[],packets=[],replies=[];
    const wait=(fn,label)=>until(fn,'dimension commands '+label,60000,false);
    const markers=['armed','detached','fence',...trips.flatMap(({world})=>
        ['changed '+world,'filter '+world,'settled '+world])];
    if (reentry) markers.push('outer','teleported','returned');
    let leg=-1,list;
    const handlers={
        respawn:p=>{ leg++;wire.push('respawn '+p.worldName+' mode='+p.gamemode); },
        // followTeleports owns the confirmation and the movement echo.
        position:p=>{
            if (trips[leg] && !(p.flags&7) && p.x===7.5 && p.y===trips[leg].y && p.z===0.5)
                positions[leg]=[p.x,p.y,p.z];
        },
        declare_commands:p=>{ packets.push(p);wire.push('tree'); },
        system_chat:p=>{
            if (p.isActionBar) return;
            const marker=markers.find(label=>p.content.includes(prefix+label));
            if (marker) wire.push(marker);
        }
    };
    async function fence(label,world,y) {
        say('execute in '+world+' positioned 7.5 '+y+' 0.5 if entity '+
            '@a[name=SoilTester,gamemode=creative,distance=..0.05] run tellraw SoilTester '+
            JSON.stringify({text:prefix+label}));
        await wait(()=>wire.includes(label),label);
    }
    async function travel(i) {
        const {world,y,token}=trips[i];
        if (reentry && i===0) {
            // Only the synchronous PlayerCommandSendEvent may initiate this transfer.
            await wait(()=>wire.includes('returned'),'outer update returned');
            assert.ok(wire.includes('teleported'),'the outer listener did not complete its teleport');
        } else if (reentry) {
            await send('soilhello dimensionprobe forgehome');
            try {
                await until(()=>log().includes('[SoilCheck/]: SOIL_DIMENSION_TELEPORTER_OK'),
                    'Forge dimension change returned the original player',15000,false);
            } catch (failure) {
                // Restore the disposable player but never accept a fallback
                // teleport as proof of the Forge ITeleporter path.
                say('execute in '+home+' run tp SoilTester 7.5 64 0.5');
                throw failure;
            }
        } else say('execute in '+world+' run tp SoilTester 7.5 '+y+' 0.5');
        await wait(()=>positions[i],'absolute arrival in '+world);
        const first=chat.length;
        await send('soilhello '+token);
        const reply=()=>chat.slice(first).find(m=>!m.overlay && m.text===hello(token));
        await wait(reply,'public command in '+world);
        replies.push(reply().text);
        await fence('settled '+world,world,y);
    }
    for (const [name,fn] of Object.entries(handlers)) bot.on(name,fn);
    try {
        await send(reentry ? 'soilhello dimensionprobe reenter' : 'soilhello dimensionprobe');
        await wait(()=>wire.includes('armed'),'probe armed');
        try { await travel(0); }
        finally {
            if (!reentry || leg>=0) await travel(1);
            // A failed callback or missing respawn packet must not strand the player.
            else say('execute in '+home+' run tp SoilTester 7.5 64 0.5');
        }
        const first=chat.length;
        await send('list');
        const response=()=>chat.slice(first).find(m=>!m.overlay && m.text.includes('commands.list.players') &&
            m.text.includes('SoilTester'));
        await wait(response,'vanilla list on return');
        list=response().text;
    } finally {
        try {
            if (wire.includes('armed')) {
                await send('soilhello dimensionprobe done');
                await wait(()=>wire.includes('detached') && read(log()).some(s=>s.startsWith('detached ')),
                    'temporary listeners removed');
                await fence('fence',home,64);
            }
        } finally {
            for (const [name,fn] of Object.entries(handlers)) bot.removeListener(name,fn);
        }
    }
    // Inspect after returning and detaching so a stale first packet cannot strand the fixture.
    return {wire,positions,trees:packets.map(roots),replies,list,events:read(log()),
        ...(reentry?{forgeReturn:log().includes('[SoilCheck/]: SOIL_DIMENSION_TELEPORTER_OK')}:{})};
}

export async function exerciseDimensionCommands(context) {
    const proof=await exerciseRound(context,false);
    verifyRound(proof,context.log(),false);
    proof.reentry=await exerciseRound(context,true);
    verifyDimensionCommands(proof,context.log());
    return proof;
}

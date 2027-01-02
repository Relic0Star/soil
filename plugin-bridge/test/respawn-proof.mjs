import assert from 'node:assert/strict';

const events=log=>[...log.matchAll(/^INFO: WITNESS respawn ([^\r\n]+)\r?\n/gm)].map(m=>m[1]);
const treeEvents=log=>[...log.matchAll(/^INFO: WITNESS respawn-tree ([^\r\n]+)\r?\n/gm)].map(m=>m[1]);
const expected=[
    'armed ignored=false',
    'event same=true reason=DEATH initial=false set=ok immediate=true',
    'tick same=true held=true clear=ok ignored=false',
    'restored same=true position=true ignored=false'
];
const clean='if entity @a[name=SoilAudience,gamemode=creative,level=0,nbt={Health:20.0f,XpP:0.0f}] '+
    'unless data entity SoilAudience Inventory[0] unless data entity SoilAudience SpawnX';

function commandRoots({nodes,rootIndex}) {
    const root=nodes?.[rootIndex];
    if (root?.flags?.command_node_type!==0 || !Array.isArray(root.children)) return null;
    return root.children.map(index=>{
        const child=nodes[index];
        return child?.flags?.command_node_type===1 ? child.extraNodeData?.name : null;
    }).sort();
}

// No PlayerCommandSendEvent listener is active at either login. Observe the
// wire from connect to disconnect so a subsequent refresh cannot mask a gap.
export function observeAudienceCommands(client) {
    const packets=[];
    const receive=packet=>packets.push(commandRoots(packet));
    client.on('declare_commands',receive);
    client.once('end',()=>client.removeListener('declare_commands',receive));
    return packets;
}

export function verifyAudienceLogin(packets) {
    assert.equal(packets.length,1,'expected a single initial command packet before respawn');
    const [roots]=packets;
    assert.ok(Array.isArray(roots) && new Set(roots).size===roots.length);
    for (const name of ['list','help','soilhello','shellotest','soilwelcome:soilhello',
        'soilwelcome:shellotest','soilinterop','soilinterop:soilinterop'])
        assert.ok(roots.includes(name),'initial command tree missing '+name);
    for (const name of ['op','deop','give','gamemode','soiladmincheck','soilwelcome:soiladmincheck','soilwelcome:list'])
        assert.ok(!roots.includes(name),'unexpected initial command '+name);
}

export function verifyRespawn(proof,log) {
    assert.deepEqual(events(log),expected,'sleep override across native player replacement');
    const {commands}=proof;
    assert.deepEqual(proof,{events:expected,checks:['pristine','alive','restored'],deaths:1,
        respawns:[{world:'minecraft:overworld',gameMode:1}],positioned:true,healed:true,commands});
    const firstLogin=log.indexOf('WITNESS login SoilAudience');
    const armed=log.indexOf('WITNESS respawn armed');
    const done=log.indexOf('WITNESS respawn restored');
    const exit=log.indexOf('WITNESS session exit armed');
    assert.ok(firstLogin>=0 && firstLogin<armed && armed<done && done<exit && exit<log.indexOf('WITNESS quit SoilAudience'),
        'respawn must complete on the original connection before logout');
    assert.doesNotMatch(log.slice(armed,done),/WITNESS (?:login|quit) SoilAudience/);
    assert.equal(commands.packets.length,1,'one merged command tree during respawn');
    const [{afterRespawn,roots}]=commands.packets;
    assert.equal(afterRespawn,true,'unfiltered tree sent before the respawn packet');
    assert.ok(Array.isArray(roots) && roots.every(name=>typeof name==='string' && name.length>0));
    assert.equal(new Set(roots).size,roots.length,'duplicate command roots');
    assert.ok(!roots.includes('list') && ['help','soilhello','soilinterop'].every(name=>roots.includes(name)),
        'expected vanilla and plugin commands with only /list removed');
    const original=[...roots,'list'].sort().join(' ');
    const {first,rejoined}=commands.connections;
    verifyAudienceLogin(rejoined);
    assert.deepEqual(first,[[...roots,'list'].sort(),roots],'one complete login then one filtered respawn');
    assert.deepEqual(rejoined,[first[0]],'reconnected account must receive one complete tree');
    assert.deepEqual(commands.events,['attached 1',
        'filter same=true sync=true after=true removed=true roots='+original,'detached 0']);
    assert.deepEqual(treeEvents(log),commands.events);
    const filter=log.indexOf('WITNESS respawn-tree filter ');
    assert.ok(log.indexOf('WITNESS respawn event ')<filter && filter<done,'command callback after PlayerRespawnEvent');
}

// The observer already has followTeleports installed. Keep its confirmations
// and the sender's rate-limited command stream intact throughout the respawn.
export async function exerciseRespawn({peer,say,send,until,chat,log}) {
    const commands={events:[],packets:[]};
    const proof={events:[],checks:[],deaths:0,respawns:[],positioned:false,healed:false,commands};
    const wait=(test,label)=>until(test,'respawn '+label,60000,false);
    async function fence(label) {
        const from=chat.length,text='SoilRespawn '+label;
        say('execute '+clean+' run tellraw SoilTester '+JSON.stringify({text}));
        await wait(()=>chat.slice(from).some(p=>!p.overlay && p.text===text),label);
        proof.checks.push(label);
    }
    const death=()=>{ proof.deaths++; };
    const respawn=p=>{ proof.respawns.push({world:p.worldName,gameMode:p.gamemode}); };
    const position=()=>{ if (proof.respawns.length) proof.positioned=true; };
    const health=p=>{ if (proof.respawns.length && p.health>0) proof.healed=true; };
    const tree=p=>commands.packets.push({afterRespawn:proof.respawns.length===1,roots:commandRoots(p)});
    const marker='SoilRespawn command fence';
    let fenced=false;
    const barrier=p=>{ if (!p.isActionBar && p.content.includes(marker)) fenced=true; };
    await fence('pristine');
    peer.on('declare_commands',tree);
    peer.on('system_chat',barrier);
    peer.on('death_combat_event',death);
    peer.on('respawn',respawn);
    peer.on('position',position);
    peer.on('update_health',health);
    try {
        await send('soilhello respawnstart');
        await wait(()=>events(log()).some(s=>s.startsWith('armed ')),'arm original player');
        try {
            say('execute '+clean+' run kill SoilAudience');
            await wait(()=>proof.deaths>0,'death packet');
            peer.write('client_command',{actionId:'perform_respawn'});
            // Wait for vanilla to load the player and send a live position before
            // asking Bukkit to return the observer to the pre-death location.
            await wait(()=>proof.positioned && proof.healed,'live player and arrival');
            await fence('alive');
        } finally {
            await send('soilhello respawnend');
            await wait(()=>events(log()).some(s=>s.startsWith('restored ')),'return to original position');
        }
        await fence('restored');
        // The tester's chat is on another connection. Drain the observer's
        // own ordered stream before counting command packets and detaching.
        say('tellraw SoilAudience '+JSON.stringify({text:marker}));
        await wait(()=>fenced,'command packet fence');
    } finally {
        peer.removeListener('declare_commands',tree);
        peer.removeListener('system_chat',barrier);
        peer.removeListener('death_combat_event',death);
        peer.removeListener('respawn',respawn);
        peer.removeListener('position',position);
        peer.removeListener('update_health',health);
    }
    proof.events=events(log());
    commands.events=treeEvents(log());
    // Defer the sleep assertions until the independent disconnect and rejoin
    // have run, including when a callback recorded an exception.
    return proof;
}

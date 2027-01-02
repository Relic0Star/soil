import assert from 'node:assert/strict';

// Keep both routes in the same ticking chunk. The push hopper has no input,
// and the pull hopper points into air, so neither can start a second route.
const routes=[
    {name:'push',lock:'8 73 12',source:'9 73 12',target:'9 72 12'},
    {name:'pull',lock:'13 73 12',source:'12 74 12',target:'12 73 12'}
];
const blocks=[
    [routes[0].source,'hopper[facing=down,enabled=false]'],[routes[0].target,'barrel[facing=up,open=false]'],
    [routes[1].source,'chest[facing=north,type=single]'],[routes[1].target,'hopper[facing=down,enabled=false]']
];
// Extend the empty north-facing chest to the east. Both hoppers touch its
// western LEFT half, but the eastern RIGHT half supplies the first 27 slots.
const west=routes[1].source,east='13 74 12',lower=routes[1].target,upper='12 75 12',upperLock='13 75 12';
const joinedRoutes=[{name:'pushdouble',lock:upperLock,hopper:upper},
    {name:'pulldouble',lock:routes[1].lock,hopper:lower}];
const joinedBlocks=[[upper,blocks[0][1]],[east,'chest[facing=north,type=right]'],
    [west,'chest[facing=north,type=left]'],[lower,blocks[3][1]]];
const floor='8 69 10',stand='8.5 70 10.5';
const air=positions=>positions.map(p=>'if block '+p+' air').join(' ');
const clear=air(['9 74 12','12 72 12','8 70 10','8 71 10','12 76 12','11 74 12','14 74 12',
    ...[73,75].flatMap(y=>['11 '+y+' 12','12 '+y+' 11','12 '+y+' 13'])]);
const extensionClear=air([east,upper,upperLock]);
const pristine=air([floor,...routes.flatMap(r=>[r.lock,r.source,r.target])])+' '+clear+' '+extensionClear;
const area='type=minecraft:item,x=5,y=-64,z=8,dx=11,dy=144,dz=8';
const noDrops='unless entity @e['+area+']';
const phases=['deny','edit','meta','allow'];
const steps=(paths,actions)=>paths.flatMap(({name})=>actions.flatMap(phase=>
    ['armed '+name+' '+phase,'seen '+name+' '+phase]));
const joinedSteps=steps(joinedRoutes,['deny','allow']);
const expected=['ready',...steps(routes,phases),'verified','double ready',
    joinedSteps[0],'stale pair quiet','nested pull blocked',...joinedSteps.slice(1),'double verified','cleanup'];
const events=log=>[...log.matchAll(/^INFO: WITNESS hoppermove ([^\r\n]+)\r?\n/gm)].map(m=>m[1]);
const staleResults=log=>[...log.matchAll(/^\[\d\d:\d\d:\d\d\] \[Server thread\/(?:INFO|ERROR)\] \[[^\]\r\n]+\]: SOIL_HOPPER_STALE_PAIR_(OK|REJECTED)\r?\n/gm)].map(m=>m[1]);
const pullResults=log=>[...log.matchAll(/^\[\d\d:\d\d:\d\d\] \[Server thread\/INFO\] \[[^\]\r\n]+\]: SOIL_HOPPER_((?:NESTED|CONTROL)_PULL_(?:BLOCKED|MOVED))\r?\n/gm)].map(m=>m[1]);
const checks=log=>[...log.matchAll(/^\[\d\d:\d\d:\d\d\] \[Server thread\/INFO\] \[minecraft\/MinecraftServer\]: (?:\[Not Secure\] )?\[Server\] SOIL_HOPPER_MOVE_(\w+)\r?\n/gm)].map(m=>m[1]);

export function verifyHopperMove(proof,log) {
    // First track the two independent routes. For the double chest, track
    // upper hopper, east, west, lower slot zero. Four filler slots stay fixed.
    // Check the two log streams separately because stdout and stderr can arrive out of order.
    const snapshots=['PRISTINE','SEEDED_1010','PUSH_DENY_1010','PUSH_EDIT_1010','PUSH_META_1010','PUSH_ALLOW_0110',
        'PULL_DENY_0110','PULL_EDIT_0110','PULL_META_0110','PULL_ALLOW_0101','VERIFIED_0101','EMPTY_0000',
        'JOINED_EMPTY_0000','JOINED_SEEDED_1010','PUSHDOUBLE_DENY_1010','PUSHDOUBLE_ALLOW_0110',
        'PULLDOUBLE_DENY_0110','PULLDOUBLE_ALLOW_0011','JOINED_VERIFIED_0011','JOINED_CLEARED_0000',
        'SINGLE_0000','RESTORED'];
    assert.deepEqual(events(log+'\n'),expected);
    assert.deepEqual(checks(log+'\n'),snapshots);
    assert.deepEqual(staleResults(log+'\n'),['OK']);
    assert.deepEqual(pullResults(log+'\n'),['CONTROL_PULL_MOVED','NESTED_PULL_BLOCKED']);
    assert.doesNotMatch(log,/Native hopper move failed/);
    assert.deepEqual(proof,{events:expected,checks:snapshots,stalePair:true,nestedPull:true,drops:0,restored:true});
}

function stack(pos,index,item) {
    const path='block '+pos+' Items[{Slot:'+index+'b}]';
    return 'if data block '+pos+' Items[{Slot:'+index+'b,id:"minecraft:'+item+'",Count:1b}] '+
        'unless data '+path+'.tag unless data '+path+'.ForgeCaps unless data '+path+'.ForgeData';
}
const single=(pos,item)=>stack(pos,0,item)+' unless data block '+pos+' Items[1]';
const diamond=pos=>single(pos,'diamond');
const owned=(pos,state,owner)=>'if block '+pos+' '+state+'{Lock:"'+owner+'"} unless data block '+pos+' LootTable';
function contents(counts,owner) {
    const conditions=[clear,extensionClear,'if block '+floor+' bedrock',...routes.map(r=>'if block '+r.lock+' redstone_block')];
    for (const [i,[pos,block]] of blocks.entries()) {
        conditions.push(owned(pos,block,owner));
        if (counts[i]==='0') conditions.push('unless data block '+pos+' Items[0]');
        else conditions.push(diamond(pos));
    }
    return conditions.join(' ');
}
function joinedContents(counts,owner) {
    const conditions=[clear,'if block '+floor+' bedrock','if block '+upperLock+' redstone_block',
        ...routes.map(r=>'if block '+r.lock+' redstone_block')];
    for (const [pos,state] of blocks.slice(0,2))
        conditions.push(owned(pos,state,owner),'unless data block '+pos+' Items[0]');
    for (const [i,[pos,state]] of joinedBlocks.entries()) {
        conditions.push(owned(pos,state,owner));
        if (pos===lower && counts!=='0000') {
            for (let j=1;j<5;j++) conditions.push(stack(pos,j,'cobblestone'));
            if (counts[i]==='1') conditions.push(stack(pos,0,'diamond'));
            conditions.push('unless data block '+pos+' Items['+(counts[i]==='1'?5:4)+']');
        } else conditions.push(counts[i]==='1' ? single(pos,pos===west?'emerald':'diamond') :
            'unless data block '+pos+' Items[0]');
    }
    return conditions.join(' ');
}

export async function exerciseHopperMove({say,send,until,positions,log:allLog}) {
    const start=allLog().length,log=()=>allLog().slice(start);
    // Mark the containers, keeping the transferred diamond completely untagged.
    const owner='soil_move_'+Date.now().toString(36);
    const prior=positions.at(-1);
    assert.ok(prior&&!(prior.flags&7),'expected an absolute hopper move origin');
    const home=[prior.x,prior.y,prior.z].map(n=>n.toFixed(8)).join(' ');
    const storage='storage soilcheck:proof '+owner;
    const away='positioned '+home+' if entity @a[name=SoilTester,gamemode=creative,distance=..0.05] '+
        'unless entity @a[x=8,y=69,z=10,dx=0,dy=3,dz=0] ';
    const wait=(fn,step)=>until(fn,'hopper move '+step,12000,false);
    async function teleport(pos) {
        const start=positions.length,[x,y,z]=pos.split(' ').map(Number);
        say('tp SoilTester '+pos);
        await wait(()=>positions.slice(start).some(p=>!(p.flags&7)&&Math.hypot(p.x-x,p.y-y,p.z-z)<0.001),'arrival '+pos);
    }
    async function fence(label,conditions,pos=stand) {
        const from=log().length;
        say('execute positioned '+pos+' if entity @a[name=SoilTester,gamemode=creative,distance=..0.05] '+
            'unless data entity SoilTester Inventory[0] '+conditions+' '+noDrops+' run say SOIL_HOPPER_MOVE_'+label);
        await wait(()=>checks(log().slice(from)).includes(label),label+' (unexpected blocks, inventory or drops retained)');
    }
    const snapshot=(label,counts,idle,read=contents)=>fence(label+'_'+counts,read(counts,owner)+
        (idle?' if data block '+idle+' {TransferCooldown:0}':''));
    const witness=(step,from)=>wait(()=>events(log().slice(from)).includes(step),step);
    async function command(action,reply) {
        const from=log().length;
        await send('soilhello hoppermove '+action);
        await witness(reply,from);
    }
    const guard=(pos,state)=>'execute '+owned(pos,state.split('[')[0],owner)+' ';
    function emptySlot(pos,state,item='diamond') {
        say(guard(pos,state)+single(pos,item)+' run item replace block '+pos+' container.0 with minecraft:air');
    }
    function seedJoined(pos,index,item) {
        const state=joinedBlocks.find(([at])=>at===pos)[1];
        say('execute '+owned(pos,state,owner)+' unless data block '+pos+' Items[{Slot:'+index+'b}] '+
            'run item replace block '+pos+' container.'+index+' with minecraft:'+item+' 1');
    }
    function clearJoined() {
        // The two physical chest blocks each use their own local slot zero.
        emptySlot(upper,'hopper');
        emptySlot(east,'chest');
        emptySlot(west,'chest','emerald');
        for (let i=1;i<5;i++)
            say(guard(lower,'hopper')+stack(lower,i,'cobblestone')+
                ' run item replace block '+lower+' container.'+i+' with minecraft:air');
        emptySlot(lower,'hopper');
    }
    function detach() {
        say(guard(upper,'hopper')+'unless data block '+upper+' Items[0] run setblock '+upper+' air');
        say(guard(east,'chest')+'unless data block '+east+' Items[0] '+owned(west,'chest',owner)+
            ' unless data block '+west+' Items[0] run setblock '+east+' air');
        say('execute if block '+upper+' air if block '+upperLock+' redstone_block run setblock '+upperLock+' air');
    }
    function removeBlocks(failed) {
        for (const [pos,state] of blocks) {
            if (failed) emptySlot(pos,state);
            // Preserve unknown contents and never turn them into drops by breaking the block.
            say(guard(pos,state)+(pos===west?'if block '+east+' air ':'')+
                'unless data block '+pos+' Items[0] run setblock '+pos+' air');
        }
        for (const {name,lock,source,target} of routes)
            say('execute if block '+(name==='push'?source:target)+' air if block '+lock+
                ' redstone_block run setblock '+lock+' air');
    }
    const failures=[];
    let armed=false,extended=false,seeded;
    await fence('PRISTINE',pristine+' unless data '+storage,home);
    try {
        say('execute '+away+'if block '+floor+' air store success '+storage+'.floor byte 1 run setblock '+floor+' bedrock keep');
        await teleport(stand);
        for (const {lock} of routes) say('setblock '+lock+' redstone_block keep');
        for (const [pos,state] of blocks) {
            const seed=routes.some(r=>r.source===pos)?',Items:[{Slot:0b,id:"minecraft:diamond",Count:1b}]':'';
            say('setblock '+pos+' '+state+'{Lock:"'+owner+'"'+seed+'} keep');
        }
        let counts='1010';
        await snapshot('SEEDED',counts);
        armed=true;
        await command('setup','ready');
        for (const {name,lock,source,target} of routes) for (const phase of phases) {
            const step=name+' '+phase;
            await command(step,'armed '+step);
            // A refusal may be retried each tick. Relock after the first witnessed
            // attempt and inspect both routes in one command without reseeding.
            const from=log().length;
            say('execute if block '+lock+' redstone_block run setblock '+lock+' air');
            try { await witness('seen '+step,from); }
            finally { say('setblock '+lock+' redstone_block keep'); }
            if (phase==='allow') counts=name==='push'?'0110':'0101';
            // Rejected moves finish the tick at zero. Successful cooldowns depend on timing.
            await snapshot((name+'_'+phase).toUpperCase(),counts,phase==='allow'?null:name==='push'?source:target);
        }
        await command('verify','verified');
        await snapshot('VERIFIED',counts);
        for (const [pos,state] of blocks) if (routes.some(r=>r.target===pos)) emptySlot(pos,state);
        await snapshot('EMPTY','0000');

        // Keep the exact single chest used by the preceding pull. Connecting
        // its neighbour must invalidate the old 27-slot Forge handler.
        extended=true;
        say('setblock '+upperLock+' redstone_block keep');
        say('execute '+owned(west,blocks[2][1],owner)+' unless data block '+west+' Items[0] run setblock '+
            east+' '+joinedBlocks[1][1]+'{Lock:"'+owner+'"} keep');
        say('execute if block '+upperLock+' redstone_block run setblock '+upper+' '+blocks[0][1]+'{Lock:"'+owner+'"} keep');
        await snapshot('JOINED_EMPTY','0000',null,joinedContents);
        // Either source item can enter the one empty slot. Once the diamond
        // wins, the emerald cannot follow while the driver waits to relock.
        for (let i=1;i<5;i++) seedJoined(lower,i,'cobblestone');
        seedJoined(west,0,'emerald');
        seedJoined(upper,0,'diamond');
        counts='1010';
        await snapshot('JOINED_SEEDED',counts,null,joinedContents);
        seeded=counts;
        await command('double','double ready');
        for (const {name,lock,hopper} of joinedRoutes) for (const phase of ['deny','allow']) {
            const step=name+' '+phase;
            await command(step,'armed '+step);
            if (step==='pushdouble deny') {
                // Ask the live Bukkit listener before unlocking. Forge and Bukkit logs
                // arrive on separate streams and their relative arrival order can vary.
                const start=log().length;
                await send('soilhello hoppermove stalepair '+owner);
                await wait(()=>staleResults(log().slice(start)).length,'stale pair result');
                assert.deepEqual(staleResults(log().slice(start)),['OK']);
                await command('stalecheck','stale pair quiet');
                assert.doesNotMatch(log().slice(start),/Native hopper move failed/);
            }
            const from=log().length;
            say('execute '+joinedContents(counts,owner)+' run setblock '+lock+' air');
            try {
                if (step==='pushdouble deny') {
                    await wait(()=>pullResults(log().slice(from)).length,'nested pull result');
                    assert.deepEqual(pullResults(log().slice(from)),['NESTED_PULL_BLOCKED']);
                }
                await witness('seen '+step,from);
            }
            finally { say('setblock '+lock+' redstone_block keep'); }
            if (phase==='allow') counts=hopper===upper?'0110':'0011';
            await snapshot((name+'_'+phase).toUpperCase(),counts,phase==='deny'?hopper:null,joinedContents);
            seeded=counts;
        }
        await command('verify','double verified');
        await snapshot('JOINED_VERIFIED',counts,null,joinedContents);
        clearJoined();
        await snapshot('JOINED_CLEARED','0000',null,joinedContents);
        seeded=false;
        detach();
        await snapshot('SINGLE','0000');
    } catch (error) { failures.push(error); }
    finally {
        try {
            if (armed) {
                if (failures.length) await command('abort','aborted');
                else await command('cleanup','cleanup');
            }
        }
        catch (error) { failures.push(error); }
        try {
            if (extended && failures.length) {
                if (seeded) {
                    // Retain unrecognized or duplicated items for inspection.
                    await snapshot('RECOVERY',seeded,null,joinedContents);
                    clearJoined();
                }
                detach();
            }
            removeBlocks(failures.length>0 && !extended);
            await teleport(home);
            say('execute '+away+'if data storage soilcheck:proof {'+owner+':{floor:1b}} if block '+floor+
                ' bedrock run setblock '+floor+' air');
            say('execute '+away+pristine+' if data '+storage+' run data remove '+storage);
            await fence('RESTORED',pristine+' unless data '+storage,home);
        } catch (error) { failures.push(error); }
    }
    if (failures.length>1) throw new AggregateError(failures,'Hopper move probe and cleanup failed: '+
        failures.map(String).join(', '),{cause:failures[0]});
    if (failures.length) throw failures[0];
    const proof={events:events(log()),checks:checks(log()),stalePair:true,nestedPull:true,drops:0,restored:true};
    verifyHopperMove(proof,log());
    return proof;
}

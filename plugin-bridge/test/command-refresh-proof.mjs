import assert from 'node:assert/strict';

const events=log=>[...log.matchAll(/^INFO: WITNESS command refresh ([^\r\n]+)\r?\n/gm)].map(m=>m[1]);
const login=['login armed','login detached'];
const ordinary=['list','help','soilhello','shellotest','soilwelcome:soilhello','soilinterop'];
const admin=['op','deop','give','gamemode','soiladmincheck','soilwelcome:soiladmincheck'];

// Attach immediately after createClient. A later permission update must never
// count as the vanilla login tree that the bridge suppressed before admission.
export function observeCommandRefresh(bot) {
    const packets=[],order=[];
    const tree=packet=>{ packets.push(packet);order.push('tree'); };
    const marker=packet=>{
        if (packet.isActionBar) return;
        for (const step of ['begin','returned','restored','flips','queued','update','recovered','fence'])
            if (packet.content.includes('SoilRefresh '+step)) order.push(step);
    };
    bot.on('declare_commands',tree);
    bot.on('system_chat',marker);
    return {packets,order,close() {
        bot.removeListener('declare_commands',tree);
        bot.removeListener('system_chat',marker);
    }};
}

function roots({nodes,rootIndex}) {
    const node=i=>{
        assert.ok(Number.isInteger(i) && i>=0 && i<nodes.length,'invalid command reference '+i);
        return nodes[i];
    };
    const root=node(rootIndex);
    assert.equal(root.flags.command_node_type,0);
    for (const entry of nodes) {
        for (const child of entry.children) node(child);
        if (entry.flags.has_redirect_node) node(entry.redirectNode);
    }
    return root.children.map(i=>{
        const child=node(i);
        assert.equal(child.flags.command_node_type,1);
        const name=child.extraNodeData.name;
        if (name==='list') assert.ok(child.flags.has_command);
        return name;
    }).sort();
}

function checkOrdinary(names) {
    assert.ok(names.every(s=>typeof s==='string' && s.length>0));
    assert.equal(new Set(names).size,names.length,'duplicate command roots');
    for (const name of ordinary) assert.ok(names.includes(name),'missing ordinary command '+name);
    for (const name of admin) assert.ok(!names.includes(name),'operator command leaked to client '+name);
}

export function verifyCommandRefresh(proof,log) {
    const {initial,trees,order}=proof;
    assert.ok(Number.isSafeInteger(initial) && initial>0,'no login tree before permission change');
    assert.equal(trees.length,initial+2,'expected one valid rebuild and one explicit recovery');
    assert.deepEqual(order,[...Array(initial).fill('tree'),'begin','returned','tree','restored',
        'flips','queued','update','tree','recovered','fence'],'a stale or repeated command tree reached the client');
    for (const names of trees) {
        checkOrdinary(names);
        assert.deepEqual(names,trees[0],'the entire ordinary command list must be restored');
    }
    const expected=[...login,'operator','demoted','returned','ordinary '+trees[0].join(' '),'restored',
        'promoted','promotion returned','retry demoted','settled','recovered'];
    assert.deepEqual(proof.events,expected);
    assert.deepEqual(events(log+'\n'),expected);
    assert.equal(proof.opsRestored,true);
    assert.equal(proof.adminDenied,true);
}

export async function exerciseCommandRefresh({observer,say,send,chat,until,log,read}) {
    const wait=(fn,label)=>until(fn,'command refresh '+label,10000,false);
    const ops=()=>JSON.parse(read('ops.json')).sort((a,b)=>a.uuid.localeCompare(b.uuid));
    const {packets,order}=observer;
    try {
        await wait(()=>packets.length && events(log()).includes('login detached'),'complete login tree');
        assert.deepEqual(events(log()),login);
        const initial=packets.length;
        for (const packet of packets) checkOrdinary(roots(packet));
        const before=ops();
        assert.ok(!before.some(o=>o.name.toLowerCase()==='soiltester' ||
            o.uuid==='5bdfd81d-9077-31af-9659-2b9583d43cf0'),'fixture must start non-OP');
        await send('soilhello treerefresh');
        await wait(()=>order.includes('restored') && events(log()).includes('restored'),'deferred rebuild');
        // The plugin starts the next phase on the server thread. Stay idle until
        // four tick ends have elapsed and it has sent one explicit recovery.
        await wait(()=>order.includes('recovered') && events(log()).includes('recovered'),'bounded permission retry');
        assert.deepEqual(order.slice(order.indexOf('flips')),['flips','queued','update','tree','recovered'],
            'both the initial send and its invalidated retry must be discarded');
        assert.deepEqual(ops(),before,'operator list changed');
        // Exercise the protected command again and fence it with a successful
        // public command on the same connection, after the listener detached.
        const start=chat.length;
        await send('soiladmincheck');
        await send('list');
        await wait(()=>chat.slice(start).some(m=>!m.overlay && m.text.includes('commands.list.players') &&
            m.text.includes('SoilTester')),'ordinary command after demotion');
        say('tellraw SoilTester '+JSON.stringify({text:'SoilRefresh fence'}));
        await wait(()=>order.includes('fence'),'packet fence');
        const adminDenied=!chat.slice(start).some(m=>m.text.includes('WITNESS admin SoilTester'));
        const proof={initial,trees:packets.map(roots),order:[...order],events:events(log()),opsRestored:true,adminDenied};
        verifyCommandRefresh(proof,log());
        return proof;
    } finally { observer.close(); }
}

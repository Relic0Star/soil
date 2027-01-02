import assert from 'node:assert/strict';

const events=log=>[...log.matchAll(/^INFO: WITNESS command tree ([^\r\n]+)\r?\n/gm)].map(m=>m[1]);
const invented='soil_tree_invented';

function inspect({nodes,rootIndex}) {
    const node=index=>{
        assert.ok(Number.isInteger(index) && index>=0 && index<nodes.length,'invalid command node '+index);
        return nodes[index];
    };
    const root=node(rootIndex);
    assert.equal(root.flags.command_node_type,0);
    let redirects=0;
    for (const entry of nodes) {
        for (const child of entry.children) node(child);
        if (entry.flags.has_redirect_node) {
            node(entry.redirectNode);
            redirects++;
        }
        assert.notEqual(entry.extraNodeData?.name,invented,'invented command serialized');
    }
    const roots=root.children.map(index=>{
        const child=node(index);
        assert.equal(child.flags.command_node_type,1,'expected a literal at the command root');
        const name=child.extraNodeData.name;
        assert.ok(typeof name==='string' && name.length>0,'missing command name');
        if (name==='list') assert.ok(child.flags.has_command,'restored /list must be executable');
        return name;
    }).sort();
    assert.equal(new Set(roots).size,roots.length,'duplicate command roots');
    return {roots,nodes:nodes.length,redirects};
}

export function verifyCommandTree(proof,log) {
    const {filtered,restored,order,reply}=proof;
    const expected=['filter '+restored.roots.length,'nested returned','filtered','execute list','restored'];
    assert.deepEqual(events(log+'\n'),expected);
    assert.deepEqual(proof.events,expected);
    assert.equal(proof.packets,2,'one declare_commands packet per explicit refresh');
    const [begin,first,hidden,list,restoring,second,done]=order;
    // Packet positions count chat entries already received. The next message has that same index.
    assert.ok(begin>=0 && begin<first && first<=hidden && hidden<list && list<restoring &&
        restoring<second && second<=done,'unexpected command refresh order '+order);
    assert.ok(reply.includes('commands.list.players') && reply.includes('SoilTester'),'/list did not execute');
    assert.ok(filtered.roots.includes('help') && !filtered.roots.includes('list'),'filtered command roots');
    assert.ok(!filtered.roots.includes(invented) && !restored.roots.includes(invented),'addition leaked');
    assert.deepEqual(restored.roots,[...filtered.roots,'list'].sort(),'refresh must restore only /list');
}

export async function exerciseCommandTree({bot,say,send,chat,until,log}) {
    const start=chat.length,packets=[];
    const wait=(fn,label)=>until(fn,'command tree '+label,10000,false);
    const marker=name=>chat.findIndex((m,i)=>i>=start && !m.overlay && m.text==='SoilTree '+name);
    const seen=name=>wait(()=>marker(name)>=0,name);
    const onTree=packet=>packets.push({packet,at:chat.length});
    bot.on('declare_commands',onTree);
    try {
        await send('soilhello tree');
        await seen('filtered');
        await send('list');
        await seen('restored');
        say('tellraw SoilTester '+JSON.stringify({text:'SoilTree fence'}));
        await seen('fence');
        await wait(()=>events(log()).includes('restored'),'restored witness');
        assert.equal(packets.length,2,'recursive updateCommands must not send another tree');
        const [first,second]=packets,hidden=marker('filtered');
        const list=chat.findIndex((m,i)=>i>hidden && !m.overlay &&
            m.text.includes('commands.list.players') && m.text.includes('SoilTester'));
        const proof={
            packets:packets.length,events:events(log()),reply:chat[list]?.text??'',
            filtered:inspect(first.packet),restored:inspect(second.packet),
            order:[marker('begin'),first.at,hidden,list,marker('restoring'),second.at,marker('restored')]
        };
        verifyCommandTree(proof,log());
        return proof;
    } finally {
        bot.removeListener('declare_commands',onTree);
    }
}

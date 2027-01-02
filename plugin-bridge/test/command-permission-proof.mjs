import assert from 'node:assert/strict';

const admin=['soiladmincheck','soilwelcome:soiladmincheck'];
const denied=[...admin,'soilwelcome:list'];
const ordinary=['list','help','soilhello','shellotest','soilwelcome:soilhello','soilwelcome:shellotest'];
const aliasReply='Hello SoilTester grantgone online=1';
const events=log=>[...log.matchAll(/^INFO: WITNESS command permission ([^\r\n]+)\r?\n/gm)].map(m=>m[1]);

function roots({nodes,rootIndex}) {
    const node=index=>{
        assert.ok(Number.isInteger(index) && index>=0 && index<nodes.length,'bad command node '+index);
        return nodes[index];
    };
    const root=node(rootIndex);
    assert.equal(root.flags.command_node_type,0);
    for (const entry of nodes) {
        for (const child of entry.children) node(child);
        if (entry.flags.has_redirect_node) node(entry.redirectNode);
        if (entry.flags.command_node_type===1)
            assert.ok(!denied.includes(entry.extraNodeData.name),'denied Bukkit literal serialized in the first tree');
    }
    return root.children.map(index=>{
        const child=node(index);
        assert.equal(child.flags.command_node_type,1);
        const name=child.extraNodeData.name;
        assert.ok(typeof name==='string' && name.length>0);
        if (ordinary.includes(name)) assert.ok(child.flags.has_command,'non-executable public root '+name);
        return name;
    }).sort();
}

export function verifyCommandPermission(proof,log) {
    assert.equal(proof.packets,1,'one refresh must send exactly one command tree');
    const names=proof.roots;
    assert.equal(new Set(names).size,names.length,'duplicate root in command tree');
    for (const name of ordinary) assert.ok(names.includes(name),'missing public root '+name);
    for (const name of [...denied,'op','deop','give','gamemode'])
        assert.ok(!names.includes(name),'unauthorized root '+name);
    // Compare the complete packet against the original event snapshot, including unrelated roots.
    const expected=['granted','roots '+[...names,...admin].sort().join(' '),
        'collision denied list soilwelcome:list','revoked',
        ...admin.map(name=>'denied '+name),'clean'];
    assert.deepEqual(events(log+'\n'),expected);
    assert.deepEqual(proof.events,expected);
    const [begin,revoked,tree,clean,requests,alias,list,fence]=proof.order;
    assert.ok(begin>=0 && begin<revoked && revoked<tree && tree<=requests &&
        revoked<clean && clean<requests && requests<=alias && alias<list && list<fence,
        'unexpected command permission packet order '+proof.order);
    assert.deepEqual(proof.replies,[aliasReply],'a protected command executed or fell back to an alias');
    assert.ok(proof.listReply.includes('commands.list.players') && proof.listReply.includes('SoilTester'),
        'vanilla /list did not execute after revocation');
}

export async function exerciseCommandPermission({bot,say,send,chat,until,log}) {
    const start=chat.length,packets=[];
    const wait=(fn,label)=>until(fn,'command permission '+label,10000,false);
    const find=(predicate,from=start)=>chat.findIndex((m,i)=>i>=from && !m.overlay && predicate(m.text));
    const marker=label=>find(text=>text==='SoilTreePerm '+label);
    // Start before the grant. A stale first tree followed by a correction must fail.
    const onTree=packet=>packets.push({packet,at:chat.length});
    bot.on('declare_commands',onTree);
    try {
        await send('soilhello treepermission');
        await wait(()=>packets.length>0 && marker('clean')>=0 && events(log()).includes('clean'),'revocation and cleanup');
        const requests=chat.length;
        for (const name of admin) await send(name);
        await send('shellotest grantgone');
        const alias=()=>find(text=>text===aliasReply,requests);
        await wait(()=>alias()>=0,'public alias after the two protected commands');
        await send('list');
        const list=()=>find(text=>text.includes('commands.list.players') && text.includes('SoilTester'),alias()+1);
        await wait(()=>list()>=0,'native list response');
        say('tellraw SoilTester '+JSON.stringify({text:'SoilTreePerm fence'}));
        await wait(()=>marker('fence')>=0,'packet fence');
        const first=packets[0];
        const proof={
            packets:packets.length,roots:roots(first.packet),events:events(log()),
            order:[marker('begin'),marker('revoked'),first.at,marker('clean'),requests,alias(),list(),marker('fence')],
            replies:chat.slice(start,marker('fence')).filter(m=>!m.overlay &&
                /^(?:WITNESS admin SoilTester|Hello SoilTester )/.test(m.text)).map(m=>m.text),
            listReply:chat[list()].text
        };
        verifyCommandPermission(proof,log());
        return proof;
    } finally { bot.removeListener('declare_commands',onTree); }
}

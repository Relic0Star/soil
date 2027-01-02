import assert from 'node:assert/strict';

// EssentialsX 2.21.2 plugin.yml. Soil registers both spellings of each label.
const labels={
    kit:['kit','ekit','kits','ekits'],
    mail:['mail','email','eemail','memo','ememo'],
    balance:['balance','bal','ebal','ebalance','money','emoney'],
    ping:['ping','echo','eecho','eping','pong','epong']
};
const watched=new Set();
for (const [key,names] of Object.entries(labels)) {
    labels[key]=names.flatMap(name=>[name,'essentials:'+name]);
    for (const name of labels[key]) watched.add(name);
}

export function observeCommands(bot) {
    return observeRoots(bot,watched,found=>Object.freeze([...found]));
}

// Both pinned AuthMe releases declare the same public labels and aliases.
// Keep the Essentials-only observer's first-tree selection independent of these.
const authGroups={
    login:['login','l','log'],register:['register','reg'],logout:['logout']
};
for (const [key,names] of Object.entries(authGroups))
    authGroups[key]=names.flatMap(name=>[name,'authme:'+name]);
authGroups.ping=labels.ping;
authGroups.balance=labels.balance;
authGroups.trigger=['trigger']; // Vanilla root with no operator requirement.
const authWatched=new Set(Object.values(authGroups).flat());

export function observeAuthCommandCounts(bot) {
    return observeRoots(bot,authWatched,found=>Object.freeze(Object.fromEntries(
        Object.entries(authGroups).map(([key,names])=>[key,names.filter(name=>found.has(name)).length])
    )),true);
}

function observeRoots(bot,targets,snapshot,firstPacket=false) {
    let count=0,initial,latest,invalid=false;
    bot.on('declare_commands',({nodes,rootIndex})=>{
        count++;
        const root=nodes?.[rootIndex];
        if (root?.flags?.command_node_type!==0 || !Array.isArray(root.children)) {
            invalid=true;
            return;
        }
        const found=new Set();
        for (const index of root.children) {
            const child=nodes[index],name=child?.extraNodeData?.name;
            if (child?.flags?.command_node_type!==1 || typeof name!=='string') invalid=true;
            if (!targets.has(name)) continue;
            if (found.has(name)) invalid=true;
            found.add(name);
        }
        // AuthMe requires a usable, filtered first packet. Essentials checks
        // the first tree that advertises any of its monitored labels.
        latest=snapshot(found);
        if (!initial && (firstPacket || found.size)) initial=latest;
    });
    return {
        get count() { return count; },
        get initial() { assert.ok(!invalid,'invalid command roots');return initial; },
        get latest() { assert.ok(!invalid,'invalid command roots');return latest; }
    };
}

function expect(tree,key,visible,stage) {
    const matches=labels[key].filter(name=>tree.includes(name));
    assert.deepEqual(matches,visible?labels[key]:[],stage+' essentials.'+key+' command roots');
    return matches.length;
}

// essentials-play persists essentials.mail for both players and essentials.kit
// only for the sender. Check the first usable tree as well as the final view.
export async function assertRestartCommands(sender,target,wait) {
    await wait(()=>sender.initial && target.initial,'Essentials command trees after restart');
    return [[sender,true,'sender'],[target,false,'recipient']].map(([observer,hasKit,role])=>{
        const sample=tree=>({mail:expect(tree,'mail',true,role),kit:expect(tree,'kit',hasKit,role)});
        return {role,packets:observer.count,initial:sample(observer.initial),latest:sample(observer.latest)};
    });
}

// In the essentials profile, record observer.count immediately before each
// LuckPerms grant. A previously visible tree cannot prove a later refresh.
export async function assertBalanceCommands(observer,wait,stage,after) {
    assert.ok(['baseline','revoked','restored'].includes(stage),'unknown balance stage');
    if (stage==='baseline') assert.equal(after,undefined);
    else assert.ok(Number.isSafeInteger(after) && after>0,'missing pre-grant packet count');
    const visible=stage!=='revoked';
    await wait(()=>observer.count>(after??0) && observer.latest.includes('essentials:ping') &&
        observer.latest.includes('essentials:balance')===visible,'Essentials balance tree '+stage);
    return {stage,before:after??0,packets:observer.count,
        ping:expect(observer.latest,'ping',true,stage),balance:expect(observer.latest,'balance',visible,stage)};
}

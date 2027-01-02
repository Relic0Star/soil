import assert from 'node:assert/strict';

const stages=['armed','cancel //set glass','rewrite //set stone -> /list','pass /list'];
const events=log=>[...log.matchAll(/^INFO: WITNESS slash command ([^\r\n]+)\r?\n/gm)].map(m=>m[1]);
const labels=['ready','cancelled','rewritten','ordinary'];
const marker=label=>'SoilSlash '+label;
const listReply=m=>!m.overlay && m.text.includes('commands.list.players') && m.text.includes('SoilTester');

function transcript(chat) {
    const packets=chat.filter(m=>!m.overlay);
    const fences=packets.filter(m=>m.text.startsWith('SoilSlash '));
    assert.deepEqual(fences.map(m=>m.text),labels.map(marker));
    const counts=labels.slice(1).map((_,i)=>packets.slice(packets.indexOf(fences[i])+1,
        packets.indexOf(fences[i+1])).filter(listReply).length);
    assert.deepEqual(counts,[0,1,1],'expected one native list response per rewrite and ordinary command');
    return {airChecks:fences.map(m=>m.text),listReplies:counts};
}

export function verifySlashCommand(proof,log,chat) {
    assert.deepEqual(events(log+'\n'),stages);
    assert.deepEqual(proof,{events:stages,...transcript(chat)});
}

// Use the existing WorldEdit selection. The caller sends the original //set
// glass immediately afterwards and verifies the edit and its undo as usual.
export async function exerciseSlashCommand({say,send,chat,until,log}) {
    const wait=(fn,label)=>until(fn,'slash command '+label,10000,false);
    const commands=['soilhello slashprobe','/set glass','/set stone','list'];
    for (const [i,command] of commands.entries()) {
        const start=chat.length;
        await send(command);
        await wait(()=>events(log()).length>i,stages[i]);
        assert.deepEqual(events(log()),stages.slice(0,i+1));
        // The server handles this console command after the player command has
        // returned. No client-side prediction or old chat line can satisfy it.
        const text=marker(labels[i]);
        say('execute if block 9 64 1 minecraft:air if block 9 64 2 minecraft:air run tellraw SoilTester '+
            JSON.stringify({text}));
        await wait(()=>chat.slice(start).some(m=>!m.overlay && m.text===text),text);
        assert.deepEqual(events(log()),stages.slice(0,i+1));
    }
    const proof={events:events(log()),...transcript(chat)};
    verifySlashCommand(proof,log(),chat);
    return proof;
}

// Exercise the replay verifier without a server, credentials, player data or plugin binaries.
import assert from 'node:assert/strict';
import {verifyAudience,audienceCounts} from './viewer-proof.mjs';
const chat=(type,display='soil-chat-'+type)=>['soil-chat-'+type,display];
const packet=([raw,display])=>({raw,display});
const transcript={
    sender:[chat('legacy','Bukkit edited'),chat('paper','Paper edited'),chat('keep'),
        chat('solo-reset'),chat('solo-filter'),chat('only-me'),chat('bukkit-private'),chat('render','View-SoilTester soil-chat-render'),
        chat('render-private','Private SoilTester'),chat('everyone'),chat('resumed')].map(packet),
    trace:{observer:[chat('render-private','Private SoilAudience'),chat('render','View-SoilAudience soil-chat-render'),chat('everyone')],
        replacement:[chat('resumed')],systemCopies:0},
    solo:['WITNESS solo reset','WITNESS solo large Bukkit','WITNESS solo large Paper',
        'WITNESS solo large direct','WITNESS solo filter'],
    log:['WITNESS login SoilAudience','soil-chat-only-console','View-console soil-chat-render',
        'Chat blocked because a renderer failed (IllegalArgumentException).','soil-chat-everyone',
        'WITNESS holding private renderer','WITNESS quit SoilAudience','WITNESS login SoilAudience',
        'WITNESS previous observer permissions retired','WITNESS replacement observer joined',
        'WITNESS private renderer resumed','soil-chat-resumed','WITNESS quit SoilAudience']
};
const replay=({trace,sender,solo,log})=>verifyAudience(trace,sender,[...solo,...log].join('\n'));
assert.deepEqual(replay(transcript),audienceCounts);
const reordered=structuredClone(transcript);
reordered.trace.observer.push(reordered.trace.observer.shift());
assert.deepEqual(replay(reordered),audienceCounts);
const edits=[
    v=>v.solo.splice(1,1),v=>v.solo.pop(),v=>v.solo.splice(1,0,'soil-chat-solo-reset'),
    v=>v.solo.push('soil-chat-solo-filter'),v=>v.solo.push('Oversized Paper x'),
    v=>v.sender.splice(3,1),v=>v.sender.splice(4,1),v=>v.sender.splice(4,0,packet(chat('large-bukkit'))),
    v=>v.sender.splice(4,0,packet(chat('large-direct'))),v=>v.sender.splice(4,0,packet(chat('large-paper'))),
    v=>v.sender.pop(),v=>v.sender[7].display='Wrong viewer',v=>v.sender[0].raw='soil-chat-muted',
    v=>v.sender.push(packet(chat('render-large'))),v=>v.trace.observer.pop(),v=>v.trace.observer.reverse(),
    v=>v.trace.observer.push(chat('bukkit-private')),v=>v.trace.observer[0][1]='Private SoilTester',
    v=>v.trace.replacement.unshift(chat('held','Previous session only')),v=>v.trace.replacement.pop(),
    v=>v.trace.systemCopies++,v=>v.trace.extra=true,v=>v.log.splice(3,1),v=>v.log.push(v.log[3]),
    v=>v.log.splice(5,1),v=>v.log.splice(6,1),v=>v.log.splice(8,1),v=>v.log.splice(9,1),
    v=>v.log.splice(10,1),v=>v.log.splice(8,2,v.log[9],v.log[8]),v=>v.log.splice(9,2,v.log[10],v.log[9]),v=>v.log.push('soil-chat-only-me'),
    v=>v.log.push('soil-chat-held'),v=>v.log.push('Previous session only'),
    v=>v.log.push('Incomplete audience'),v=>v.log.push('soil-chat-render-large'),v=>v.log.push('soil-chat-resumed')
];
for (const [i,edit] of edits.entries()) {
    const changed=structuredClone(transcript);
    edit(changed);
    assert.throws(()=>replay(changed),assert.AssertionError,'false chat proof '+i);
}
console.log('PASS two cross-sender orders and',edits.length,'incorrect audience or reconnect receipts rejected');

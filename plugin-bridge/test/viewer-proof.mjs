// A delayed private reply must be confined to the original connection. The
// second sender's own reply has no ordering constraint relative to the first.
import assert from 'node:assert/strict';

export const audienceCounts=Object.freeze({sender:8,solo:2,oversizedShared:3,observer:3,replacement:1,console:4,systemCopies:0,rendererWarnings:1});
export function verifyAudience(trace,playerChat,output) {
    assert.ok(trace&&Array.isArray(trace.observer)&&Array.isArray(trace.replacement));
    const {observer,replacement,systemCopies}=trace;
    assert.deepEqual(trace,{observer,replacement,systemCopies:0});
    const talk=playerChat.filter(p=>p.raw.startsWith('soil-chat-')).map(p=>[p.raw,p.display]);
    const same=s=>['soil-chat-'+s,'soil-chat-'+s];
    assert.deepEqual(talk,[['soil-chat-legacy','Bukkit edited'],['soil-chat-paper','Paper edited'],same('keep'),
        same('solo-reset'),same('solo-filter'),same('only-me'),same('bukkit-private'),['soil-chat-render','View-SoilTester soil-chat-render'],
        ['soil-chat-render-private','Private SoilTester'],same('everyone'),same('resumed')]);
    assert.deepEqual(observer.filter(([raw])=>raw==='soil-chat-render-private'),
        [['soil-chat-render-private','Private SoilAudience']]);
    assert.deepEqual(observer.filter(([raw])=>raw!=='soil-chat-render-private'),
        [['soil-chat-render','View-SoilAudience soil-chat-render'],same('everyone')]);
    assert.deepEqual(replacement,[same('resumed')]);
    const enter='WITNESS login SoilAudience',leave='WITNESS quit SoilAudience';
    const start=output.indexOf(enter);
    assert.ok(start>=0);
    const before=output.slice(0,start);
    const submitted=before.match(/WITNESS solo (?:reset|filter|large (?:Bukkit|Paper|direct))/g);
    assert.deepEqual(submitted,['WITNESS solo reset','WITNESS solo large Bukkit','WITNESS solo large Paper',
        'WITNESS solo large direct','WITNESS solo filter']);
    // Also check late console copies after the first observer connects.
    assert.doesNotMatch(output,/soil-chat-(?:solo-|large-)|Oversized (?:Bukkit|Paper|direct)/);
    const log=output.slice(start);
    const events=log.match(/WITNESS (?:login SoilAudience|quit SoilAudience|holding private renderer|private renderer resumed|replacement observer joined|previous observer permissions retired)/g);
    assert.deepEqual(events,[enter,'WITNESS holding private renderer',leave,enter,
        'WITNESS previous observer permissions retired','WITNESS replacement observer joined',
        'WITNESS private renderer resumed',leave]);
    const lines=log.match(/soil-chat-[a-z-]+/g);
    assert.deepEqual(lines,['soil-chat-only-console','soil-chat-render','soil-chat-everyone','soil-chat-resumed']);
    assert.ok(log.includes('View-console soil-chat-render'));
    assert.doesNotMatch(log,/Previous session only|Incomplete audience|Private Soil|View-Soil/);
    const rendererWarnings=(log.match(/Chat blocked because a renderer failed \(IllegalArgumentException\)\./g)??[]).length;
    const summary={sender:talk.length-3,solo:talk.filter(([raw])=>raw.startsWith('soil-chat-solo-')).length,
        oversizedShared:submitted.filter(line=>line.includes(' large ')).length,
        observer:observer.length,replacement:replacement.length,
        console:lines.length,systemCopies,rendererWarnings};
    assert.deepEqual(summary,audienceCounts);
    return summary;
}

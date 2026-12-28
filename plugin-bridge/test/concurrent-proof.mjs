// Validate the published summary offline. Two raw summaries can be supplied for
// a repeat run. Output contains no player lists, private paths or chat logs.
import {readFileSync} from 'node:fs';
import {basename} from 'node:path';
import assert from 'node:assert/strict';
import {createHash} from 'node:crypto';
import {verifyHealth} from '../../test/integration/tick-health.mjs';

const proof=JSON.parse(readFileSync(new URL('../test-results.json',import.meta.url),'utf8'));
const plugins=JSON.parse(readFileSync(new URL('plugins.json',import.meta.url),'utf8'));
const libraries=readFileSync(new URL('../dependencies.lock',import.meta.url),'utf8')
    .split(/\r?\n/).filter(s=>s.startsWith('runtime ')).map(s=>s.split(/\s+/));
const modes=['forgeperms','luckperms'];
function verifyInventory(raw) {
    const expected={};
    const names=['mods/regionforge-1.20.1-0.5.6.jar','mods/soil-plugins-1.20.1-0.1.1.jar',
        'mods/test-soilcheck.jar','mods/soilwhere-mod.jar','plugins/soilwhere-plugin.jar',
        'soil-libs/soil-runtime-1.20.1-0.1.1.jar',
        ...['bukkit','spigot','paper','interop'].map(k=>'plugins/test-'+k+'.jar')];
    for (const name of names) {
        const sha=proof.sha256[basename(name)];
        assert.match(sha,/^[a-f0-9]{64}$/);
        expected[name]=sha;
    }
    for (const [,sha,name] of libraries) expected['soil-libs/'+name]=sha;
    const forge=raw.mode==='forgeperms';
    for (const plugin of plugins) {
        const {name,type,sha256}=plugin;
        if (/^(worldedit-bukkit-|EssentialsX-)/.test(name)) continue;
        if (type==='forge'?!forge:forge&&name.startsWith('LuckPerms-')) continue;
        const dir=type==='forge'?'mods/':name.startsWith('Expansion-')?'plugins/PlaceholderAPI/expansions/':'plugins/';
        expected[dir+name]=sha256;
    }
    if (raw.sha256) assert.deepEqual(raw.sha256,expected);
    const index=Object.keys(expected).sort().map(key=>expected[key]+'  '+key+'\n').join('');
    return createHash('sha256').update(index).digest('hex');
}
function validate(raw,mode) {
    const {handler,count,sessions,areas,windows,ticks,events,commands,health,code,errors,
        locationReplies,locationDenials,drained,emptyAfterQuit}=raw;
    assert.equal(raw.mode,mode);
    assert.equal(handler,mode==='forgeperms'?'luckperms:permission_handler':'soilplugins:bridge');
    assert.equal(count,24);
    assert.equal(sessions,36);
    assert.equal(areas,6);
    assert.equal(windows,6);
    assert.equal(code,0);
    assert.deepEqual(errors,[]);
    assert.equal(raw.reason,undefined);
    assert.equal(drained,true);
    assert.equal(emptyAfterQuit,true);
    assert.equal(locationReplies,count*(4+windows));
    assert.equal(locationDenials,count/2);
    assert.deepEqual(events,['entered 24','attachment isolation','deny 12 soilcheck.granted',
        'deny 12 soilwhere.position','async 12/24','unset 12 soilcheck.granted','unset 12 soilwhere.position',
        'quit 12','entered 12','async 24/24','fresh sessions',...Array(windows).fill('async 24/24'),
        'quit 24','all disconnected, queues empty']);
    const sequence=['soilhello','soilwhere','soilinterop','soilinterop','soilinterop','soilwhere','soilinterop',
        'soilwhere','soilinterop','soilhello','soilwhere','soilinterop'];
    for (let i=0;i<windows;i++) sequence.push('soilinterop','soilinterop','soilwhere','soilhello');
    assert.equal(commands.length,sequence.length);
    for (const [i,item] of commands.entries()) {
        assert.deepEqual(Object.keys(item),['clients','command','lastReplyMs']);
        assert.equal(item.command,sequence[i]);
        assert.equal(item.clients,i===3?count/2:count);
        assert.ok(Number.isSafeInteger(item.lastReplyMs)&&item.lastReplyMs>=0);
    }
    assert.equal(health.length,windows);
    assert.equal(ticks,health.reduce((total,s)=>total+s.elapsed,0));
    for (const sample of health) {
        assert.deepEqual(Object.keys(sample),['elapsed','rows']);
        assert.ok(Number.isSafeInteger(sample.elapsed)&&sample.elapsed>=105);
        verifyHealth(sample.rows,100);
    }
    const inventorySha256=verifyInventory(raw);
    if (!raw.sha256) assert.equal(raw.inventorySha256,inventorySha256);
    return {mode,handler,count,sessions,areas,windows,ticks,events,commands,health,code,errors,
        locationReplies,locationDenials,drained,emptyAfterQuit,inventorySha256};
}
const files=process.argv.slice(2);
if (files.length) {
    assert.equal(files.length,2,'Expected two summary.json files, Forge then Bukkit');
    const checks=files.map((file,i)=>{
        const raw=JSON.parse(readFileSync(file,'utf8'));
        assert.ok(raw.sha256);
        return validate(raw,modes[i]);
    });
    console.log(JSON.stringify(checks,null,2));
} else {
    assert.equal(proof.concurrent.length,2);
    assert.equal(proof.diagnosticPasses.length,2);
    for (const [i,mode] of modes.entries()) {
        const raw=proof.concurrent[i];
        assert.deepEqual(validate(raw,mode),raw);
        const diagnostic=proof.diagnosticPasses[i];
        assert.equal(diagnostic.mode,mode);
        assert.equal(diagnostic.handler,raw.handler);
        assert.equal(diagnostic.inventorySha256,raw.inventorySha256);
        assert.equal(diagnostic.code,0);
        const stages=diagnostic.stages;
        assert.deepEqual(stages.map(s=>s.stage),['ready','join-6','join-12','join-18','join-24','spread',
            'first-commands','permission-changes','logout','rejoin-30','rejoin-36','repeat-commands','quit-and-save']);
        for (const [j,sample] of stages.entries()) {
            const prev=stages[j-1]??{samples:0,over100:0,maxMs:0};
            assert.ok(Number.isSafeInteger(sample.samples)&&sample.samples>prev.samples&&sample.samples<1200);
            assert.ok(Number.isSafeInteger(sample.over100)&&sample.over100>=prev.over100&&
                sample.over100-prev.over100<=sample.samples-prev.samples);
            assert.ok(Number.isFinite(sample.maxMs)&&sample.maxMs>=prev.maxMs);
        }
        const windows=raw.health.map(item=>item.rows[0]);
        console.log('PASS',mode,raw.count,'players,',raw.sessions,'sessions,',
            raw.commands.reduce((s,c)=>s+c.clients,0),'command replies,',
            raw.locationReplies,'position responses including',raw.locationDenials,'denied,',
            windows.reduce((s,h)=>s+h.samples,0),'sampled ticks, min window TPS',Math.min(...windows.map(s=>s.tps)));
    }
}

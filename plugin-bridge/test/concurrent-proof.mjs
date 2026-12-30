// Check the published runs offline, or sanitize two fresh steady / diagnostic
// runs or one burst run. Never copy a server log or player identifier to the report.
import {existsSync,readFileSync,realpathSync} from 'node:fs';
import {basename} from 'node:path';
import {fileURLToPath} from 'node:url';
import assert from 'node:assert/strict';
import {createHash} from 'node:crypto';
import {verifyHealth} from '../../test/integration/tick-health.mjs';

// Importing the scenario checks for a fresh run must not load historical results.
const direct=process.argv[1] && existsSync(process.argv[1]) && realpathSync(process.argv[1])===fileURLToPath(import.meta.url);
const proof=direct?JSON.parse(readFileSync(new URL('../test-results.json',import.meta.url),'utf8')):null;
const plugins=JSON.parse(readFileSync(new URL('plugins.json',import.meta.url),'utf8'));
const libraries=readFileSync(new URL('../dependencies.lock',import.meta.url),'utf8')
    .split(/\r?\n/).filter(s=>s.startsWith('runtime ')).map(s=>s.split(/\s+/));
const modes=['forgeperms','luckperms'];
function jars(withExample) {
    const expected={};
    const names=['mods/regionforge-1.20.1-0.5.7.jar','mods/soil-plugins-1.20.1-0.1.1.jar',
        'mods/test-soilcheck.jar',
        'soil-libs/soil-runtime-1.20.1-0.1.1.jar',
        ...['bukkit','spigot','paper','interop'].map(k=>'plugins/test-'+k+'.jar')];
    if (withExample) names.push('mods/soilwhere-mod.jar','plugins/soilwhere-plugin.jar');
    for (const name of names) {
        const sha=proof.sha256[basename(name)];
        assert.match(sha,/^[a-f0-9]{64}$/);
        expected[name]=sha;
    }
    for (const [,sha,name] of libraries) expected['soil-libs/'+name]=sha;
    return expected;
}
function verifyInventory(raw,addon='where') {
    const expected=jars(addon==='where'||addon==='farm-stop');
    if (addon!=='where') {
        assert.ok(addon==='quiet'||addon==='display'||addon==='farm-stop');
        const name=addon==='display'?'soilplaceholders-plugin.jar':'soilquietstop-plugin.jar';
        assert.match(proof.sha256[name],/^[a-f0-9]{64}$/);
        expected['plugins/'+name]=proof.sha256[name];
    }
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
export function validate(raw,mode,kind,checkFiles=verifyInventory) {
    const repeats=kind==='burst'?4:0;
    const {handler,count,sessions,areas,windows,ticks,events,commands,health,code,errors,
        locationReplies,locationDenials,drained,emptyAfterQuit}=raw;
    assert.equal(raw.mode,mode);
    assert.equal(handler,mode==='forgeperms'?'luckperms:permission_handler':'soilplugins:bridge');
    const quiet=kind==='farm-stop',farm=kind==='farm'||quiet;
    const walking=kind==='walk'||farm;
    assert.equal(count,walking?40:24);
    assert.equal(sessions,count+count/2+count*repeats);
    assert.equal(areas,count/4);
    assert.equal(windows,walking?12:kind==='steady'?6:0);
    assert.equal(code,0);
    assert.deepEqual(errors,[]);
    assert.equal(raw.reason,undefined);
    assert.equal(drained,true);
    assert.equal(emptyAfterQuit,true);
    assert.equal(locationReplies,count*(4+windows+repeats));
    assert.equal(locationDenials,count/2);
    const half=count/2,all='async '+count+'/'+count;
    assert.deepEqual(events,['entered '+count,'attachment isolation','deny '+half+' soilcheck.granted',
        'deny '+half+' soilwhere.position','async '+half+'/'+count,'unset '+half+' soilcheck.granted',
        'unset '+half+' soilwhere.position','quit '+half,'entered '+half,all,'fresh sessions',
        ...Array(windows).fill(all),...Array(repeats).fill(['quit '+count,'entered '+count]).flat(),
        'quit '+count,'all disconnected, queues empty']);
    const sequence=['soilhello','soilwhere','soilinterop','soilinterop','soilinterop','soilwhere','soilinterop',
        'soilwhere','soilinterop','soilhello','soilwhere','soilinterop'];
    for (let i=0;i<windows;i++) sequence.push('soilinterop','soilinterop','soilwhere','soilhello');
    for (let i=0;i<repeats;i++) sequence.push('soilwhere','soilhello','soilinterop');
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
    const inventorySha256=checkFiles(raw,quiet?'farm-stop':'where');
    if (!raw.sha256) assert.equal(raw.inventorySha256,inventorySha256);
    const result={mode,handler,count,sessions,areas,windows,ticks,events,commands,health,code,errors,
        locationReplies,locationDenials,drained,emptyAfterQuit,inventorySha256};
    if (walking) {
        assert.deepEqual(raw.movement,{stepPackets:40*windows*count,blocksPerPlayer:16*windows,
            confirmedCrossings:count*windows,corrections:0});
        if (farm) {
            if(quiet) {
                const {elapsedMs}=raw.quietStop;
                assert.ok(Number.isSafeInteger(elapsedMs)&&elapsedMs>=3000&&elapsedMs<46000);
                assert.deepEqual(raw.quietStop,{elapsedMs,dispatches:1});
                result.quietStop=raw.quietStop;
            } else assert.equal(raw.quietStop,undefined);
            const {transferred}=raw.farm;
            assert.equal(transferred.length,count);
            for(const amount of transferred) assert.ok(Number.isSafeInteger(amount)&&amount>0&&amount<=320);
            assert.deepEqual(raw.farm,{areas,cows:24*areas,hoppers:4*areas,itemsBefore:320*count,
                itemsAfter:320*count,transferred});
            return {...result,movement:raw.movement,farm:raw.farm};
        }
        assert.equal(raw.farm,undefined);
        return {...result,movement:raw.movement};
    }
    if (kind==='steady') return result;
    const stages=stageMetrics(raw,kind);
    if (kind==='phases') return {mode,handler,inventorySha256,stages,code};
    const {pacing,joinBatches}=raw;
    const {rate,peak}=pacing;
    assert.ok(Number.isSafeInteger(rate)&&rate>=0&&rate<=16);
    assert.ok(Number.isSafeInteger(peak)&&(rate===0?peak===0:peak>0&&peak<=count));
    const queued=rate?sessions:0;
    assert.deepEqual(pacing,{rate,capacity:Math.min(128,rate*40),pending:0,peak,
        queued,released:queued,departed:0,overflow:0,stopped:0,errors:0});
    assert.deepEqual(joinBatches.map(x=>x.clients),[24,12,24,24,24,24]);
    for (const batch of joinBatches) {
        assert.deepEqual(Object.keys(batch),['clients','readyMs']);
        assert.ok(Number.isSafeInteger(batch.readyMs)&&batch.readyMs>0);
    }
    return {...result,pacing,joinBatches,stages};
}

// The 1200-tick window must not have rolled between any two checkpoints.
// A new maximum can be attributed to a phase only while that holds.
function stageMetrics(raw,kind) {
    const stages=raw.sha256?raw.phases.map(({stage,rows})=>{
        const {samples,intervalOver100:over100,intervalMax:maxMs,workMax:workMaxMs}=verifyHealth(rows)[1];
        return {stage,samples,over100,maxMs,workMaxMs};
    }):raw.stages;
    const burst=kind==='burst';
    const order=['ready',...(burst?[]:['join-6','join-12','join-18']),'join-24','spread',
        'first-commands','permission-changes','logout',...(burst?[]:['rejoin-30']),'rejoin-36','repeat-commands'];
    if (burst) for(let i=1;i<=4;i++) order.push('rejoin-'+(36+24*i),'repeat-'+i);
    assert.deepEqual(stages.map(s=>s.stage),[...order,'quit-and-save']);
    for (const [j,s] of stages.entries()) {
        assert.deepEqual(Object.keys(s),['stage','samples','over100','maxMs','workMaxMs']);
        const prev=stages[j-1]??{samples:0,over100:0,maxMs:0,workMaxMs:0};
        assert.ok(Number.isSafeInteger(s.samples)&&s.samples>prev.samples&&s.samples<1200);
        assert.ok(Number.isSafeInteger(s.over100)&&s.over100>=prev.over100&&s.over100-prev.over100<=s.samples-prev.samples);
        assert.ok(Number.isFinite(s.maxMs)&&s.maxMs>=prev.maxMs&&s.maxMs>0);
        assert.ok(Number.isFinite(s.workMaxMs)&&s.workMaxMs>=prev.workMaxMs&&s.workMaxMs<=s.maxMs);
        if (s.over100) assert.ok(s.maxMs>=100);
        else assert.ok(s.maxMs<=100);
    }
    return stages;
}
function load(file) {
    const raw=JSON.parse(readFileSync(file,'utf8'));
    assert.ok(raw.sha256&&modes.includes(raw.mode));
    return raw;
}
function verifyRejection(raw) {
    const {mode,phase,checks,code,pacing}=raw;
    assert.equal(mode,'bridge');
    assert.equal(phase,'paced-denial');
    assert.equal(code,0);
    assert.ok(Number.isSafeInteger(checks)&&checks>=62);
    const {released}=pacing;
    assert.ok(released===1||released===2);
    assert.deepEqual(pacing,{rate:1,capacity:40,pending:0,peak:1,queued:2,released,departed:2-released,
        overflow:0,stopped:0,errors:0});
    if (raw.sha256) {
        assert.deepEqual(raw.sha256,jars(false));
        assert.deepEqual(raw.errors,[]);
        assert.deepEqual(raw.bad,[]);
        assert.equal(raw.reason,undefined);
        assert.equal(raw.mark.length,checks);
        for (const key of ['WITNESS login SoilTester','WITNESS pre-login SoilRefused','pre-login rejection',
            'paced login queue drained']) assert.ok(raw.mark.includes(key));
    }
    return {mode,phase,checks,code,pacing};
}
function verifyDisplay(raw,mode,restart) {
    const {phase,returning,displayChecks,checks,code}=raw;
    assert.equal(raw.mode,mode);
    assert.equal(phase,restart?'group-restore':'group-store');
    assert.equal(returning,restart);
    assert.equal(code,0);
    assert.ok(Number.isSafeInteger(checks)&&checks>=80);
    const expected=restart?[['restart',true,false],['removed',false,true]]:
        [['initial',false,true],['inherited',true,false],['denied',false,false],['unset',true,false]];
    assert.deepEqual(displayChecks,expected.map(([stage,secret,granted])=>({stage,secret,granted})));
    const inventorySha256=verifyInventory(raw,'display');
    if (raw.sha256) {
        assert.deepEqual(raw.errors,[]);
        assert.deepEqual(raw.bad,[]);
        assert.equal(raw.reason,undefined);
        assert.equal(raw.mark.length,checks);
        assert.ok(raw.mark.includes('Soil placeholders active, aliases=4'));
        const handler=mode==='forgeperms'?'luckperms:permission_handler':'soilplugins:bridge';
        assert.ok(raw.mark.includes('Active Forge permission handler '+handler));
        for (const {stage,secret,granted} of displayChecks) {
            const text=[secret,granted,granted,false,'%soil_unlisted%'].join('|');
            assert.ok(raw.mark.includes('SoilDisplay-'+stage+'='+text));
        }
    } else assert.equal(raw.inventorySha256,inventorySha256);
    return {mode,phase,returning,displayChecks,checks,code,inventorySha256};
}
function verifyQuietStop(raw) {
    const {mode,phase,code,checks,quietStop}=raw;
    assert.equal(mode,'forgeperms');
    assert.equal(phase,'normal');
    assert.equal(code,0);
    assert.ok(Number.isSafeInteger(checks)&&checks>=90);
    const {elapsedMs}=quietStop;
    assert.ok(Number.isSafeInteger(elapsedMs)&&elapsedMs>=3000&&elapsedMs<30000);
    assert.deepEqual(quietStop,{elapsedMs,playerRefused:true,occupiedRefused:true,manualCancel:true,
        loginCancel:true,dispatches:1});
    const inventorySha256=verifyInventory(raw,'quiet');
    if (raw.sha256) {
        assert.deepEqual(raw.bad,[]);
        assert.deepEqual(raw.errors,[]);
        assert.equal(raw.reason,undefined);
        assert.equal(raw.mark.length,checks);
        for(const marker of ['SoilQuietStop requires the server console.','SoilQuietStop refused: players online.',
                'already waiting.','cancelled.','idle.','SoilQuietStop cancelled by login activity.',
                'normal shutdown completed','pre-login rejection','Active Forge permission handler luckperms:permission_handler'])
            assert.ok(raw.mark.includes(marker),marker);
    } else assert.equal(raw.inventorySha256,inventorySha256);
    return {mode,phase,code,checks,quietStop,inventorySha256};
}
// Exercise rejection paths on copies, leaving the published samples untouched.
function rejectionTests() {
    let checks=0;
    const reject=(source,verify,change)=>{
        const copy=structuredClone(source);
        change(copy);
        assert.throws(()=>verify(copy),assert.AssertionError);
        checks++;
    };
    const steady=proof.e5.concurrent[0];
    const check=kind=>r=>validate(r,'forgeperms',kind);
    for (const change of [
        r=>r.handler='soilplugins:bridge',
        r=>r.errors.push('server logged an error despite exit 0'),
        r=>r.drained=false,
        r=>r.locationDenials--,
        r=>r.commands.pop(),
        r=>r.health[0].rows[0].samples--,
        r=>{r.ticks+=100-r.health[0].elapsed;r.health[0].elapsed=100},
        r=>r.inventorySha256=proof.e5.concurrent[1].inventorySha256
    ]) reject(steady,check('steady'),change);
    reject(proof.walking[0],check('walk'),r=>r.movement.corrections++);
    reject(proof.farms[0],check('farm'),r=>r.farm.itemsAfter--);
    reject(proof.farms[0],check('farm'),r=>r.farm.transferred[0]=0);
    reject(proof.e5.shutdownFarms[0],check('farm-stop'),r=>r.quietStop.elapsedMs=2999);
    reject(proof.e5.shutdownFarms[0],check('farm-stop'),r=>r.quietStop.dispatches++);
    reject(proof.quietStop,verifyQuietStop,r=>r.quietStop.playerRefused=false);
    reject(proof.placeholderPasses[1],r=>verifyDisplay(r,'forgeperms',true),r=>r.displayChecks[0].secret=false);
    reject(proof.pacedDenial,verifyRejection,r=>r.pacing.pending++);
    reject(proof.burstPasses[1],check('burst'),r=>r.pacing.released--);
    reject(proof.burstPasses[0],check('burst'),r=>r.stages.at(-1).samples=1200);
    console.log('PASS',checks,'invalid permission, timing, inventory and shutdown results rejected');
}
function checkPublished() {
    assert.deepEqual(verifyQuietStop(proof.quietStop),proof.quietStop);
    console.log('PASS console-only quiet shutdown, player refused, login and manual cancellation');
    assert.equal(proof.placeholderPasses.length,4);
    for (const [i,raw] of proof.placeholderPasses.entries()) {
        const mode=modes[Math.floor(i/2)];
        assert.deepEqual(verifyDisplay(raw,mode,i%2===1),raw);
        console.log('PASS',mode,'SoilPlaceholders',raw.phase,raw.displayChecks.length,'permission states');
    }
    assert.deepEqual(verifyRejection(proof.pacedDenial),proof.pacedDenial);
    console.log('PASS plugin pre-login refusal, both negotiation tasks drained');
    checkHost(proof,'i9-13980HX');
    assert.deepEqual(proof.e5.environment,{cpu:'E5-2666 v3',logicalProcessors:20,java:17,os:'Linux',
        requestedProcessors:6,heapLimitMiB:2800,cohosted:true});
    checkHost(proof.e5,proof.e5.environment.cpu);
    // Retain the failed original shutdown separately. A zero exit code did
    // not cancel the worker timeout, even though all dimensions were saved.
    const issue=proof.e5.shutdownFailure;
    assert.deepEqual(issue,{mode:'forgeperms',count:40,windows:12,serverExitCode:0,passed:false,
        loginSessions:60,saveToErrorSeconds:60,matchedWorkerStacks:4,
        inventorySha256:proof.e5.farms[0].inventorySha256,itemsBefore:12800,itemsAfter:12800,transferred:7160,
        diagnostic:'Timed out waiting for the LuckPerms worker thread pool to terminate'});
    console.log('KNOWN FAILURE E5 Forge LuckPerms immediate shutdown,',issue.saveToErrorSeconds,'s after save');
    rejectionTests();
}
function checkHost(runs,machine) {
    console.log('Verifying protocol client results on',machine);
    assert.equal(runs.concurrent.length,2);
    assert.equal(runs.walking.length,2);
    assert.equal(runs.farms.length,2);
    assert.equal(runs.shutdownFarms.length,2);
    assert.equal(runs.diagnosticPasses.length,2);
    for (const [i,mode] of modes.entries()) {
        const raw=runs.concurrent[i];
        assert.deepEqual(validate(raw,mode,'steady'),raw);
        const moving=runs.walking[i];
        assert.deepEqual(validate(moving,mode,'walk'),moving);
        assert.equal(moving.inventorySha256,raw.inventorySha256);
        console.log('PASS',mode,moving.count,'walking clients,',moving.movement.confirmedCrossings,
            'confirmed chunk crossings, min window TPS',Math.min(...moving.health.map(s=>s.rows[0].tps)));
        const loaded=runs.farms[i];
        assert.deepEqual(validate(loaded,mode,'farm'),loaded);
        assert.equal(loaded.inventorySha256,raw.inventorySha256);
        console.log('PASS',mode,loaded.farm.cows,'live cows,',loaded.farm.hoppers,'hoppers,',
            loaded.farm.itemsAfter,'items accounted for, min window TPS',Math.min(...loaded.health.map(s=>s.rows[0].tps)));
        const shutdown=runs.shutdownFarms[i];
        assert.deepEqual(validate(shutdown,mode,'farm-stop'),shutdown);
        assert.notEqual(shutdown.inventorySha256,raw.inventorySha256);
        console.log('PASS',mode,shutdown.count,'farm players, one console stop after',shutdown.quietStop.elapsedMs,'ms');
        const diagnostic=runs.diagnosticPasses[i];
        assert.deepEqual(diagnostic,{mode,handler:raw.handler,inventorySha256:raw.inventorySha256,
            stages:stageMetrics(diagnostic,'phases'),code:0});
        const windows=raw.health.map(item=>item.rows[0]);
        console.log('PASS',mode,raw.count,'players,',raw.sessions,'sessions,',
            raw.commands.reduce((s,c)=>s+c.clients,0),'command replies,',
            raw.locationReplies,'position responses including',raw.locationDenials,'denied,',
            windows.reduce((s,h)=>s+h.samples,0),'sampled ticks, min window TPS',Math.min(...windows.map(s=>s.tps)));
    }
    // Counterbalance run order. Every run uses a fresh JVM and world.
    const order=[0,1,1,0,1,0,0,1];
    assert.equal(runs.burstPasses.length,order.length);
    for (const [i,raw] of runs.burstPasses.entries()) {
        const mode=modes[Math.floor(i/4)];
        assert.ok(!raw.sha256);
        assert.deepEqual(validate(raw,mode,'burst'),raw);
        assert.equal(raw.pacing.rate,order[i]);
        assert.equal(raw.inventorySha256,runs.concurrent[Math.floor(i/4)].inventorySha256);
        console.log('PASS',mode,'rate',raw.pacing.rate,raw.sessions,'sessions,',
            raw.commands.reduce((s,c)=>s+c.clients,0),'replies, peak pending',raw.pacing.peak,
            'first batch',raw.joinBatches[0].readyMs,'ms, max interval',raw.stages.at(-1).maxMs,'ms');
    }
}
if (direct) main(process.argv.slice(2));
function main(files) {
    if (!files.length) checkPublished();
    else if (files[0]==='--quiet') {
        assert.equal(files.length,2,'Expected --quiet plugin-<run>.json');
        console.log(JSON.stringify(verifyQuietStop(load(files[1])),null,2));
    } else if (files[0]==='--display') {
        assert.equal(files.length,5,'Expected Forge store/restore then Bukkit store/restore');
        const runs=files.slice(1).map((f,i)=>verifyDisplay(load(f),modes[Math.floor(i/2)],i%2===1));
        console.log(JSON.stringify(runs,null,2));
    } else if (files[0]==='--denial') {
        assert.equal(files.length,2,'Expected --denial plugin-<run>.json');
        const raw=JSON.parse(readFileSync(files[1],'utf8'));
        assert.ok(raw.sha256);
        console.log(JSON.stringify(verifyRejection(raw),null,2));
    } else if (files[0]==='--burst') {
        assert.equal(files.length,2,'Expected --burst summary.json');
        const raw=load(files[1]);
        console.log(JSON.stringify(validate(raw,raw.mode,'burst'),null,2));
    } else {
        const kind=['--phases','--walk','--farm','--farm-stop'].includes(files[0])?files[0].slice(2):'steady';
        if(kind!=='steady') files.shift();
        assert.equal(files.length,2,'Expected two summary.json files, Forge then Bukkit');
        console.log(JSON.stringify(files.map((file,i)=>validate(load(file),modes[i],kind)),null,2));
    }
}

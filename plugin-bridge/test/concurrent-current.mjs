// Check one current local load run or two independent LuckPerms backends.
// --record <parent> verifies six fresh deployments. --check needs only source
// and the anonymous reports. Neither action starts a server.
// Use only test-results/soil-load-<label>/summary.json from concurrent.mjs.
// Neither local logs, player identifiers nor individual timings are printed.
import assert from 'node:assert/strict';
import {createHash} from 'node:crypto';
import {spawnSync} from 'node:child_process';
import fs from 'node:fs';
import path from 'node:path';
import {fileURLToPath} from 'node:url';
import {parseHealth} from '../../test/integration/tick-health.mjs';
import {inventory,receipt} from './common-profiles.mjs';
import {validate} from './concurrent-proof.mjs';
import {startFarm} from './farm.mjs';

const sha=data=>createHash('sha256').update(data).digest('hex');
const read=name=>fs.readFileSync(new URL(name,import.meta.url));
const modes=['forgeperms','luckperms'];
const versions={minecraft:'1.20.1',forge:'47.4.32',java:17,regionForge:'0.5.9',pluginBridge:'0.1.5'};
const core='regionforge-1.20.1-0.5.9.jar';
const buildFiles=['mods/'+core,'mods/soil-plugins-1.20.1-0.1.5.jar','soil-libs/soil-runtime-1.20.1-0.1.5.jar',
    'mods/test-soilcheck.jar','mods/soilwhere-mod.jar','plugins/soilwhere-plugin.jar',
    ...['bukkit','spigot','paper','interop'].map(k=>'plugins/test-'+k+'.jar')];

export function currentInventory(common,mode,build) {
    assert.ok(modes.includes(mode));
    for(const [key,value] of Object.entries(versions))assert.equal(common[key],value);
    const expected=inventory('essentials',build);
    for(const key of Object.keys(expected))if(key.startsWith('plugins/'))delete expected[key];
    for(const file of buildFiles) {
        const name=path.basename(file);
        assert.equal(build[name],common.sha256[name],'current build differs from common report');
        expected[file]=build[name];
    }
    const forge=mode==='forgeperms';
    for(const {name,type,sha256} of JSON.parse(read('plugins.json'))) {
        if (/^(worldedit-bukkit-|EssentialsX-)/.test(name)) continue;
        if (type==='forge'?!forge:forge&&name.startsWith('LuckPerms-'))continue;
        expected[(type==='forge'?'mods/':name.startsWith('Expansion-')?'plugins/PlaceholderAPI/expansions/':'plugins/')+name]=sha256;
    }
    for(const digest of Object.values(expected))assert.match(digest,/^[0-9a-f]{64}$/);
    assert.equal(Object.keys(expected).filter(k=>k.includes('/LuckPerms-')).length,1);
    return expected;
}

function verifySessions(log,label,count,windows) {
    const prefix='sp'+sha(label).slice(0,6),sessions=new Map();
    const phases=[];
    for(const entry of log.matchAll(/WITNESS (pre-login|login|quit) (\w+)/g)) {
        const [,action,name]=entry;
        if(!sessions.has(name))sessions.set(name,[]);
        sessions.get(name).push(action);
        if(action!=='pre-login')phases.push({action,index:entry.index});
    }
    assert.equal(sessions.size,count);
    assert.deepEqual(phases.map(p=>p.action),[...Array(count).fill('login'),...Array(count/2).fill('quit'),
        ...Array(count/2).fill('login'),...Array(count).fill('quit')]);
    // The runner waits for all responses to a batch before advancing. No
    // ordering or per-player attribution is assumed within a batch.
    const grants=[...log.matchAll(/WITNESS permission worker-to-owner grant=(true|false)\b/g)];
    assert.equal(grants.length,count*(windows+2));
    const batches=[];
    for(let i=0;i<grants.length;i+=count) {
        assert.equal(grants.slice(i,i+count).filter(m=>m[1]==='true').length,i===0?count/2:count);
        batches.push({first:grants[i].index,last:grants[i+count-1].index});
    }
    assert.ok(batches[1].first>phases[2*count-1].index);
    const cycle=['pre-login','login','quit'];
    for(let i=0;i<count;i++) {
        const name=prefix+String(i).padStart(2,'0');
        assert.deepEqual(sessions.get(name),i%2?cycle:[...cycle,...cycle]);
        for(const node of ['soilcheck.granted','soilwhere.position']) {
            const deny=log.indexOf('Set '+node+' to false for '+name+' ');
            const unset=log.indexOf('Unset '+node+' for '+name+' ');
            if(i%2)assert.ok(deny<0 && unset<0);
            else assert.ok(deny>phases[count-1].index && deny<batches[0].first &&
                unset>batches[0].last && unset<phases[count].index);
        }
    }
    return {batches,firstQuit:phases[2*count].index,lastQuit:phases.at(-1).index};
}

async function verifyLog(raw,log,label) {
    const {mode,count,windows,handler,health}=raw;
    assert.doesNotMatch(log,/^SEVERE:|^Exception in thread|^Caused by:|\/(?:ERROR|FATAL)\]|^java\..*(?:Error|Exception):|moved too quickly|moved wrongly|ThreadingDetector|Accessing LegacyRandomSource from multiple threads|Timed out waiting for the LuckPerms worker thread pool/im);
    assert.match(log,/\bjava version 17(?:[.\s]|$)/im);
    assert.equal(log.split('Done (').length,2);
    // A dedicated server need not print a mod table. Check startup messages
    // before players can join. The versioned core JAR and digest are verified
    // separately against the common build and the installed inventory.
    const firstLogin=log.indexOf('WITNESS pre-login ');
    assert.ok(firstLogin>log.indexOf('Done ('));
    const startup=new Set(log.slice(0,firstLogin).split(/\r?\n/).map(line=>line.split(']: ').at(-1)));
    for(const message of [
        'Forge mod loading, version '+versions.forge+', for MC '+versions.minecraft+' with MCP 20230612.114412',
        'MinecraftForge v'+versions.forge+' Initialized','Starting minecraft server version '+versions.minecraft,
        '[RegionForge] bootMixins=MODDED vanillaHooksSkipped=22',
        '[RegionForge] compatProfile=strict furnacePolicy=false campfirePolicy=false',
        '[RegionForge] RegionForge enabled=true dimensions=unreviewed-mods regions=true workers=3 cellChunks=4 machines=false'
    ])assert.ok(startup.has(message),'missing startup evidence: '+message);
    for(const token of ['WITNESS mod-to-plugin plugin:ready primary=true','Active Forge permission handler '+handler,
        'Soil plugins 0.1.5 | enabled='+(mode==='forgeperms'?8:9)+' failed=0','SoilWhere 1.0.0',
        'mod:soilwhere/v1/position','plugin:soilwhere/v1/current',
        'logins rate=0 capacity=0 pending=0 peak=0 queued=0 released=0 departed=0 overflow=0 stopped=0 errors=0'])
        assert.ok(log.includes(token));
    const {batches,firstQuit,lastQuit}=verifySessions(log,label,count,windows);
    const rows=[...log.matchAll(/\bhealth window=\d+[^\r\n]*?workOver56=(\d+) workOver50=(\d+)/g)];
    assert.equal(rows.length,2*windows);
    for(const row of rows)assert.equal(row[1],row[2]);
    assert.ok(firstQuit>rows.at(-1).index);
    const times=[...log.matchAll(/\bThe time is (\d+)/g)];
    const timeAt=index=>times.findLast(m=>m.index<index);
    const initial=timeAt(batches[2].first);
    assert.ok(initial && initial.index>batches[1].last);
    let previous=Number(initial[1]),after=initial.index;
    for(const [i,sample] of health.entries()) {
        const short=rows[2*i],long=rows[2*i+1],stamp=timeAt(short.index);
        const grant=batches[i+2];
        assert.ok(grant.first>after && stamp && grant.last<stamp.index);
        const now=Number(stamp[1]);
        assert.equal(now-previous,sample.elapsed);
        assert.deepEqual(parseHealth(short[0]+'\n'+long[0],100),sample.rows);
        if(i>0)assert.ok(sample.rows[1].samples>=Math.min(1200,health[i-1].rows[1].samples+1));
        previous=now;
        after=long.index;
    }
    // Replay the same cow census and per-hopper conservation checks on the
    // two logged phases, without running commands or opening the game world.
    if(raw.farm) {
        const phases=[log.slice(0,rows[0].index),'',log.slice(rows.at(-1).index)];
        const finish=await startFarm(count,async()=>phases.shift());
        assert.deepEqual(await finish(),raw.farm);
    } else assert.doesNotMatch(log,/SOIL_LOCKED_\d+_OK|\[soilfarm\]|Summoned new Cow|has the following block data: \[/);
    const queue='pending=0/1024 deferred=0/64 bytes=0/4194304';
    const empty='There are 0 of a max of '+count+' players online';
    let at=rows.at(-1).index;
    for(const token of [queue,'There are '+count+' of a max of '+count+' players online',empty,queue,
        'Saved the game',empty,queue,'Soil plugin runtime closed','All dimensions are saved']) {
        at=log.indexOf(token,at+1);
        assert.ok(at>=0,'incomplete drain, save or shutdown sequence');
        if(token===empty)assert.ok(at>lastQuit);
    }
}

export function verifyReceipt(local,summary,log,kind) {
    assert.deepEqual(local,{version:1,kind,runnerSha256:sha(read('concurrent.mjs')),
        summarySha256:sha(summary),logSha256:sha(log)});
}

export async function verifyCurrent(raw,log,label,expected) {
    assert.match(label,/^[a-z0-9-]{1,20}$/);
    assert.ok(modes.includes(raw.mode));
    const kind=raw.farm?'farm':raw.movement?'walk':'steady';
    const fields=['mode','handler','count','sessions','windows','ticks','areas','events','commands','health',
        'locationReplies','locationDenials','drained','emptyAfterQuit','code','errors','sha256'];
    if (kind!=='steady')fields.push('movement');
    if (kind==='farm')fields.push('farm');
    assert.deepEqual(Object.keys(raw).sort(),fields.sort());
    validate(raw,raw.mode,kind,row=>{
        assert.deepEqual(row.sha256,expected);
        return receipt(expected);
    });
    for(const {lastReplyMs} of raw.commands)assert.ok(lastReplyMs>0 && lastReplyMs<=30000);
    await verifyLog(raw,log,label);
    const rows=raw.health.map(s=>s.rows[0]);
    // Do not spread fields from an input file into the output. Command timings
    // are the last reply of each batch, not individual client latencies.
    return {mode:raw.mode,kind,clients:raw.count,sessions:raw.sessions,areas:raw.areas,windows:raw.windows,
        elapsedTicks:raw.ticks,sampledTicks:100*rows.length,minTps:Math.min(...rows.map(s=>s.tps)),
        highestWorkP95Ms:Math.max(...rows.map(s=>s.workP95)),maxIntervalMs:Math.max(...rows.map(s=>s.intervalMax)),
        intervalsOver100Ms:rows.reduce((n,s)=>n+s.intervalOver100,0),
        commandReplies:raw.commands.reduce((n,c)=>n+c.clients,0),
        slowestBatchMs:Math.max(...raw.commands.map(c=>c.lastReplyMs)),
        asyncPermissionReplies:raw.count*(raw.windows+2),asyncPermissionDenials:raw.count/2,
        positionReplies:raw.locationReplies,positionDenials:raw.locationDenials,
        ...(raw.movement?{stepPackets:raw.movement.stepPackets,blocksPerPlayer:raw.movement.blocksPerPlayer,
            confirmedCrossings:raw.movement.confirmedCrossings,corrections:raw.movement.corrections}:{}),
        ...(raw.farm?{cows:raw.farm.cows,hoppers:raw.farm.hoppers,items:raw.farm.itemsAfter,
            transferred:raw.farm.transferred.reduce((a,b)=>a+b,0)}:{})};
}

export function verifyPair(runs) {
    assert.ok(runs.length===1 || runs.length===2);
    assert.equal(new Set(runs.map(r=>r.mode)).size,runs.length);
    assert.equal(new Set(runs.map(r=>r.kind)).size,1);
}

// Published results contain only six fixed scenarios and the 100-tick rows.
// A local --record run checks the private receipts, logs and installed JARs.
// Offline review can recompute counts and window statistics, not reconstruct
// packet timings, exact inter-window activity or the original server logs.
const plan=['steady','walk','farm'].flatMap(kind=>modes.map(mode=>({kind,mode})));
const reportFile=new URL('../../docs/results/v0.5.9/clients.json',import.meta.url);

function provenance(commonText) {
    const common=JSON.parse(commonText);
    const inventorySha256=Object.fromEntries(modes.map(mode=>[mode,receipt(currentInventory(common,mode,common.sha256))]));
    return {...versions,commonSha256:sha(commonText),coreSha256:common.sha256[core],
        runnerSha256:sha(read('concurrent.mjs')),inventorySha256};
}

function publicSample({tps,workP95,intervalMax,intervalOver100}) {
    for(const n of [tps,workP95,intervalMax])
        assert.ok(Number.isFinite(n) && !Object.is(n,-0) && n===Number(n.toFixed(2)));
    assert.ok(tps>0 && tps<=20 && intervalMax>0 && workP95>=0 && workP95<=intervalMax);
    assert.ok(Number.isSafeInteger(intervalOver100) && !Object.is(intervalOver100,-0)
        && intervalOver100>=0 && intervalOver100<=100);
    // TPS is capped at 20 and values are rounded to two decimals. A maximum
    // printed as 100.00 can lie on either side of the strict 100 ms limit.
    assert.ok(intervalOver100 ? intervalMax>=100 : intervalMax<=100);
    // TickHealth uses the 95th ordered value. At least six intervals include
    // work at or above that value. Bound their total without assuming that
    // they are distinct from the intervals over 100 ms.
    if(workP95>100)assert.ok(intervalOver100>=6);
    const otherMs=Math.max(0,(intervalOver100-1)*100,5*(workP95-.005));
    assert.ok(intervalMax-.005+otherMs<=100000/(tps-.005));
    const upperMs=intervalOver100*(intervalMax+.005)+(100-intervalOver100)*Math.min(100,intervalMax+.005);
    if(tps<20)assert.ok(upperMs>=100000/(tps+.005));
    return {tps,workP95,intervalMax,intervalOver100};
}

function publicRun(row,{kind,mode}) {
    const moving=kind!=='steady',clients=moving?40:24,windows=moving?12:6;
    const {elapsedTicks,slowestBatchMs,transferred}=row;
    assert.ok(Number.isSafeInteger(elapsedTicks) && elapsedTicks>=105*windows && elapsedTicks<=2147483647);
    assert.ok(Number.isSafeInteger(slowestBatchMs) && slowestBatchMs>0 && slowestBatchMs<=30000);
    if(kind==='farm')assert.ok(Number.isSafeInteger(transferred) && transferred>=clients && transferred<=320*clients);
    assert.ok(Array.isArray(row.samples) && row.samples.length===windows);
    const samples=row.samples.map(publicSample);
    // Every command wave targets every client except the initial revoke
    // wave, which only targets the even half of the test population.
    const expected={mode,kind,clients,sessions:clients*3/2,areas:clients/4,windows,elapsedTicks,sampledTicks:windows*100,
        minTps:Math.min(...samples.map(s=>s.tps)),highestWorkP95Ms:Math.max(...samples.map(s=>s.workP95)),
        maxIntervalMs:Math.max(...samples.map(s=>s.intervalMax)),
        intervalsOver100Ms:samples.reduce((n,s)=>n+s.intervalOver100,0),
        commandReplies:clients*(12+4*windows)-clients/2,slowestBatchMs,
        asyncPermissionReplies:clients*(windows+2),asyncPermissionDenials:clients/2,
        positionReplies:clients*(windows+4),positionDenials:clients/2,
        ...(moving?{stepPackets:40*windows*clients,blocksPerPlayer:16*windows,confirmedCrossings:windows*clients,corrections:0}:{}),
        ...(kind==='farm'?{cows:24*clients/4,hoppers:clients,items:320*clients,transferred}:{}),samples};
    assert.deepEqual(row,expected);
    return expected;
}

// The report is always rebuilt from an allowlist. Reject extra fields even
// inside a single sample instead of copying data from a private run.
export function clientsReport(rows,commonText=read('../common-results.json')) {
    assert.ok(Array.isArray(rows) && rows.length===plan.length);
    const runs=plan.map(spec=>{
        const matches=rows.filter(row=>row.mode===spec.mode && row.kind===spec.kind);
        assert.equal(matches.length,1,'missing or duplicate client workload');
        return publicRun(matches[0],spec);
    });
    return {...provenance(commonText),runs};
}

export function verifyClientsReport(proof,commonText=read('../common-results.json')) {
    try {
        const expected=clientsReport(proof.runs,commonText);
        assert.deepEqual(proof,expected);
        return expected;
    } catch {
        // Caller may render this error in public logs. Never attach the input.
        assert.fail('Invalid or stale anonymous client report');
    }
}

function fixtureFiles(parent) {
    const base=fs.realpathSync(parent);
    const fixtures=fs.readdirSync(base,{withFileTypes:true})
        .filter(entry=>entry.isDirectory() && fs.existsSync(path.join(base,entry.name,'.regionforge-test-only')));
    assert.equal(fixtures.length,plan.length);
    return fixtures.map(entry=>{
        const results=path.join(base,entry.name,'test-results');
        assert.equal(fs.realpathSync(results),results);
        const folders=fs.readdirSync(results).filter(name=>name.startsWith('soil-load-'));
        assert.equal(folders.length,1);
        const file=path.join(results,folders[0],'summary.json');
        assert.equal(fs.realpathSync(file),file);
        return file;
    });
}

function regular(filename) {
    const info=fs.lstatSync(filename);
    assert.ok(info.isFile() && info.nlink===1 && fs.realpathSync(filename)===filename);
    return fs.readFileSync(filename);
}
function deployed(root) {
    const files={};
    for(const dir of ['mods','plugins','plugins/PlaceholderAPI/expansions','soil-libs']) {
        for(const name of fs.readdirSync(path.join(root,dir)).filter(n=>/\.jar$/i.test(n)))
            files[dir+'/'+name]=sha(regular(path.join(root,dir,name)));
    }
    return files;
}

let stage='expected one or two local summary.json files';
async function checkLocal(args,commonText,record) {
    stage='current build or common report';
    const common=JSON.parse(commonText);
    const build=Object.fromEntries(buildFiles.map(file=>{
        const name=path.basename(file);
        return [name,sha(read((name===core?'../../build/':'../build/')+name))];
    }));
    const roots=new Set(),runs=[];
    for(const arg of args) {
        stage='local fixture layout or summary';
        const summary=fs.realpathSync(arg),folder=path.dirname(summary),results=path.dirname(folder),root=path.dirname(results);
        assert.equal(path.basename(summary),'summary.json');
        assert.equal(path.basename(results),'test-results');
        const label=path.basename(folder).match(/^soil-load-([a-z0-9-]{1,20})$/)?.[1];
        assert.ok(label && !roots.has(root));
        roots.add(root);
        assert.equal(regular(path.join(root,'.regionforge-test-only')).toString().trim(),'Disposable test server.');
        const summaryBytes=regular(summary),raw=JSON.parse(summaryBytes);
        const log=regular(path.join(folder,'server.log'));
        stage='local summary, log or runner receipt mismatch';
        verifyReceipt(JSON.parse(regular(path.join(folder,'receipt.json'))),summaryBytes,log,
            raw.farm?'farm':raw.movement?'walk':'steady');
        stage='release versions or build digests';
        const expected=currentInventory(common,raw.mode,build);
        stage='installed JAR inventory';
        assert.deepEqual(deployed(root),expected,'deployed jars differ from the active build and pinned manifests');
        stage='load assertions or server log';
        const run=await verifyCurrent(raw,log.toString(),label,expected);
        if (record)run.samples=raw.health.map(s=>publicSample(s.rows[0]));
        runs.push(run);
    }
    return runs;
}

async function main(args) {
    const [action,parent]=args;
    if(action==='--record' || action==='--check') {
        stage='use --record <parent> or --check';
        assert.ok(action==='--record'?args.length===2 && parent.trim():args.length===1);
        stage='common report and core build';
        const common=read('../common-results.json');
        const checked=spawnSync(process.execPath,[fileURLToPath(new URL('common-report.mjs',import.meta.url)),'--check'],
            {cwd:fileURLToPath(new URL('../../',import.meta.url)),stdio:'ignore',windowsHide:true});
        assert.equal(checked.status,0);
        assert.deepEqual(read('../common-results.json'),common);
        if(action==='--record') {
            stage='expected six separate marked fixtures with one load result each';
            const files=fixtureFiles(parent);
            const runs=await checkLocal(files,common,true);
            stage='six complete client workloads';
            const report=clientsReport(runs,common);
            const output=JSON.stringify(report,null,2)+'\n';
            verifyClientsReport(JSON.parse(output),common);
            assert.deepEqual(read('../common-results.json'),common);
            stage='writing a new clients.json without overwriting an existing report';
            fs.writeFileSync(reportFile,output,{flag:'wx'});
        }
        stage='anonymous client report';
        verifyClientsReport(JSON.parse(fs.readFileSync(reportFile)),common);
        console.log(action==='--record'?'PASS verified six local runs and recorded anonymous client results':
            'PASS six anonymous client summaries, build digests and 100-tick samples. No local logs, JARs or client timings replayed.');
        return;
    }
    assert.ok(args.length===1 || args.length===2);
    const runs=await checkLocal(args,read('../common-results.json'),false);
    stage='paired backend or workload mismatch';
    verifyPair(runs);
    console.log(JSON.stringify({...versions,runs},null,2));
}
if(process.argv[1] && fs.existsSync(process.argv[1]) && fs.realpathSync(process.argv[1])===fileURLToPath(import.meta.url)) {
    try { await main(process.argv.slice(2)); }
    catch {
        // Assertion details can include unfiltered local records and player identifiers.
        console.error('FAIL current load verification - '+stage);
        process.exitCode=1;
    }
}

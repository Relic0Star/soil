// Run the full offline checks before creating or accepting a public server ZIP.
// No downloads, test servers, report generation or publishing.
import assert from 'node:assert/strict';
import {execFileSync} from 'node:child_process';
import {createHash} from 'node:crypto';
import fs from 'node:fs';
import path from 'node:path';
import {fileURLToPath} from 'node:url';
import {cases} from '../test/integration/cases.mjs';
import {verifyDrops} from '../test/integration/drop-proof.mjs';
import {verifyReadFixtures} from '../test/read-compat/proof.mjs';

const root=fileURLToPath(new URL('../',import.meta.url));
const readFile=name=>fs.readFileSync(path.join(root,name));
const execute=(cmd,args)=>execFileSync(cmd,args,{cwd:root,windowsHide:true,stdio:'inherit'});
const suite='docs/results/v0.5.9/';
const core='regionforge-1.20.1-0.5.9.jar';
const probe='regionforgeprobe.jar';

// Results.mjs checks the recorded runs. Also bind that record to this build,
// including the test-only probe and the two distinct setup programs.
function verifyBuild(read) {
    const json=name=>JSON.parse(read(name).toString('utf8'));
    const digest=name=>createHash('sha256').update(read(name)).digest('hex');
    const index=json(suite+'index.json');
    const bridge=json('plugin-bridge/common-results.json');
    assert.deepEqual([index.version,index.game,index.forge,index.java],['0.5.9','1.20.1','47.4.32',17]);
    assert.deepEqual([bridge.regionForge,bridge.minecraft,bridge.forge,bridge.java,bridge.pluginBridge],
        [index.version,index.game,index.forge,index.java,'0.1.5']);
    const ids=cases().map(t=>t.id);
    assert.equal(new Set(ids).size,147,'Review the release matrix when changing the suite');
    assert.deepEqual(index.cases.map(t=>t.id),ids,'Incomplete or reordered core suite');
    const fixtures=new Set([...bridge.profiles,...bridge.crowd,bridge.authFailures].map(p=>p.mode));
    for(const r of bridge.regressions)fixtures.add(r.fixture);
    for(const b of bridge.exampleBundles)fixtures.add(b.mode+'-bundle');
    assert.equal(fixtures.size,27,'Incomplete plugin matrix');

    assert.equal(index.modSha256,digest('build/'+core),core);
    assert.equal(index.probeSha256,digest('build/'+probe),probe);
    assert.equal(index.setupSha256,digest('build/regionforge-setup.jar'),'Core setup');
    assert.equal(bridge.sha256[core],index.modSha256,'Core and plugin suites tested different builds');
    for(const name of ['soil-plugins-installer.jar','soil-plugins-1.20.1-0.1.5.jar',
            'soil-runtime-1.20.1-0.1.5.jar','soil-server-setup.jar'])
        assert.equal(bridge.sha256[name],digest('plugin-bridge/build/'+name),name);
    for(const name of ['launch','bypass']) {
        const run=json(suite+name+'.json');
        assert.equal(run.sha256,index.modSha256,name+' core');
        assert.equal(run.setupSha256,index.setupSha256,name+' setup');
    }
    for(const mode of ['baseline','auto','disabled','guard']) {
        const row=json(suite+'tracking/'+mode+'.json');
        assert.equal(row.mode,mode);
        assert.equal(row.passed,true,mode+' tracking');
        if(mode==='baseline')assert.deepEqual(row.sha256,{});
        else assert.equal(row.sha256[core],index.modSha256,mode+' tracking core');
    }
    const owner=json(suite+'reads-disabled.json');
    assert.equal(owner.mode,'probe');
    assert.deepEqual(owner.sha256,{[core]:index.modSha256,[probe]:index.probeSha256},'Owner-read control');

    verifyReadFixtures(json(suite+'reads-modified.json'),index.modSha256);
    const drop=json(suite+'drop-conflict.json');
    const rival=drop.sha256['soildropcompat.jar'];
    assert.match(rival,/^[0-9a-f]{64}$/);
    assert.match(drop.world,/^rf-live-[a-z0-9-]+$/);
    assert.deepEqual(drop,{world:drop.world,mode:'drop-conflict',
        sha256:{[core]:index.modSha256,[probe]:index.probeSha256,'soildropcompat.jar':rival},
        runs:drop.runs,unique:133,basins:4,custom:1,passed:true});
    assert.equal(drop.runs.length,2);
    for(const r of drop.runs) {
        const {updates,friction,elapsed,frictionCalls,overlap,animalTicks,entityPeak}=r;
        for(const x of [updates,friction,elapsed,frictionCalls,overlap,animalTicks,entityPeak])
            assert.ok(Number.isSafeInteger(x)&&x>0);
        assert.ok(updates>=37*elapsed&&friction>=frictionCalls&&frictionCalls>=32);
        assert.ok(overlap>=2&&overlap<=4&&entityPeak>=2&&animalTicks>=96*elapsed);
        assert.deepEqual(r,{updates,friction,wrongOwner:0,...verifyDrops(r,r===drop.runs[0],false,true),
            animals:96,overlap,animalTicks,entityPeak});
    }
}

export function verifyServer(args,run=execute,read=readFile) {
    const pack=args[0]==='--pack',extra=args.slice(3);
    const input=s=>s?.trim()&&!s.startsWith('--');
    assert.ok(pack?input(args[1])&&input(args[2])&&(!extra.length||
        (extra.length===2&&extra[0]==='--authme-source'&&input(extra[1]))):
        args[0]==='--check'&&args.length===2&&input(args[1]),
        'node tools/VerifyServer.mjs --pack <Forge> <new output directory> [--authme-source <cache or test directory>] | --check <release directory>');
    const output=path.resolve(args[pack?2:1]);
    const home=process.env.JAVA17_HOME||process.env.JAVA_HOME;
    const java=home?path.resolve(home,'bin',process.platform==='win32'?'java.exe':'java'):'java';
    run(process.execPath,['tools/Results.mjs','--check']);
    run(process.execPath,['plugin-bridge/test/common-report.mjs','--check','--build']);
    run(process.execPath,['tools/PluginReport.mjs','--check']);
    run(process.execPath,['plugin-bridge/test/mixed-proof.mjs','--check']);
    verifyBuild(read);
    if(pack) {
        // Exercise the actual public installer, including its inactive bridge.
        // The two regular launch cases use the standalone core installer.
        const forge=path.resolve(args[1]);
        run(process.execPath,['plugin-bridge/test/server-setup.mjs',forge,...(extra.length?[path.resolve(extra[1])]:[])]);
        run(java,['tools/Release.java',forge,output,'--server-only']);
    }
    run(java,['tools/CheckServer.java',output]);
}

if(process.argv[1] && fs.realpathSync(process.argv[1])===fileURLToPath(import.meta.url)) {
    verifyServer(process.argv.slice(2));
    console.log('PASS 147 core cases, 5 additional controls, competing drop hook, 27 plugin fixtures, mixed Forge saves and one server-only ZIP');
}

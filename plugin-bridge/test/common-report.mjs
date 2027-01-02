// Read only anonymous summaries from disposable fixtures. Never export console
// output, connection data, player identifiers, configuration or account files.
import assert from 'node:assert/strict';
import {createHash} from 'node:crypto';
import fs from 'node:fs';
import path from 'node:path';
import {fileURLToPath} from 'node:url';
import {spawnSync} from 'node:child_process';
import {loadTrials,profiles,guarded,withLibrary,withChat,inventory,receipt,selectedPlugins,dualLogin,regression,knownPlatform,utilityMods} from './common-profiles.mjs';
import {verifyCrowd,quantiles,population} from './common-load.mjs';
import {rejectionLabels} from './auth-failures.mjs';
import {verifyAudience,audienceCounts} from './viewer-proof.mjs';
import {verifyRegistry,verifyPlayerSaves,expectedRegistry,expectedEdit,verifyEditedContainers,verifySealedLoot} from './registry-proof.mjs';
import {verifyInteractions,expectedInteractions,interactionChecks} from './interaction-proof.mjs';
import {verifyNativeChest} from './native-chest-proof.mjs';
import {verifyNativeViewers} from './native-viewers-proof.mjs';
import {verifyHopperMove} from './hopper-move-proof.mjs';
import {verifyHopperPickup} from './hopper-pickup-proof.mjs';
import {verifyBucket} from './bucket-proof.mjs';
import {verifyEntityUse} from './entity-use-proof.mjs';
import {verifyMove} from './move-proof.mjs';
import {verifyEvents} from './event-proof.mjs';

const root=fileURLToPath(new URL('../',import.meta.url));
const file=name=>path.join(root,name);
const target=file('common-results.json');
const json=f=>JSON.parse(fs.readFileSync(f,'utf8'));
const sha=data=>createHash('sha256').update(data).digest('hex');
const names=[
    'regionforge-1.20.1-0.5.9.jar',
    'soil-plugins-installer.jar',
    'soil-plugin-api-1.20.1-0.1.5.jar',
    'soil-plugins-1.20.1-0.1.5.jar',
    'soil-runtime-1.20.1-0.1.5.jar',
    'test-soilcheck.jar',
    'test-region-roundtrip.jar',
    'test-interop.jar',
    'test-bukkit.jar',
    'test-spigot.jar',
    'test-paper.jar',
    'soilwhere-mod.jar',
    'soilwhere-plugin.jar',
    'soilplaceholders-plugin.jar',
    'soilquietstop-plugin.jar',
    'test-library-probe-cmilib.jar',
    'test-library-probe-cmilib-1596.jar',
    'soil-server-setup.jar'
];
const deployment=names.filter((_,i)=>[0,1,3,4].includes(i));
const extras=['authme-negative','forgeperms-bundle','luckperms-bundle'];
const selection=mode=>mode==='authme-negative'?'authme':loadTrials.includes(mode)?'full-stack':mode;
const summary=(mode,restart)=>{
    if(mode==='essentials-play')return {restart,checks:['all-enabled','plugin-hooks',
        ...(restart?['kit-restored-on-restart','migrated-text-and-preserved-modern-mail','mail-read-clear-and-separate-permissions']:
            ['newcomer-kit-and-denied-command','tools-kit-denial-grant-cooldown-and-inventory','native-gamemode-roundtrip',
                'walk-speed-roundtrip','mute-blocked-and-released','mail-sent-to-offline-recipient']),
        'drained-and-saved','clean-stop'],platformWarnings:1,code:0};
    if(loadTrials.includes(mode))return {restart,checks:['all-enabled','registration-services-ready','authme-sqlite-cache-off','plugin-hooks',
        'simultaneous-locked-then-authenticated-'+population,restart?'all-balances-restored':'distinct-transfer-pairs',
        'all-connected-command-movement-chat','drained-and-saved','clean-stop'],platformWarnings:1,code:0};
    const checks=['all-enabled'],external=mode.startsWith('cmilib');
    if(mode==='full-utility')checks.push('four-mod-strict-dimension-guard');
    if(guarded(mode))checks.push('registration-services-ready');
    if(mode==='authme'||mode==='authme-legacy')checks.push('authme-sqlite-cache-off');
    if(!external)checks.push('plugin-hooks');
    if(guarded(mode))checks.push((restart?'restart':'fresh')+'-commands-motion-item-chat-masked',
        restart?'login-saved-account':'register-login','allowed-motion-item-chat');
    if(!external) {
        if(!restart)checks.push('default-deny','grant-and-credit','saved-home-and-warp');
        checks.push('home-warp-spawn-coordinates','flight-on-off');
        if(!restart)checks.push('shared-cooldown-and-permission');
        checks.push('heal-clears-slowness-feed-whois','revoke-regrant');
        if(dualLogin(mode))checks.push('second-commands-motion-item-chat-masked',
            restart?'saved-login-alias':'register-alias','independent-authenticated-sessions');
        if(withChat(mode)){
            if(restart&&mode==='essentials-chat')checks.push('native-team-prefix');
            checks.push('nickname-colored-native-chat-'+(guarded(mode)&&!dualLogin(mode)?1:2));
        }
        if(!guarded(mode)||dualLogin(mode))checks.push('direct-message-tpa-accept-back',restart?'payment-preserved':'payment-both-balances');
    }
    if(mode==='full-utility'&&!restart)checks.push('player-password-changed');
    if(guarded(mode)&&!restart)checks.push('logout-commands-motion-item-chat-masked','logout-login',
        'reconnect-commands-motion-item-chat-masked','reconnected-new-session');
    if(withLibrary(mode))checks.push('library-enabled-help-expansion','library-deny-and-console-reload');
    if(external)checks.push('external-consumer-player-item-nbt-head-overlay');
    checks.push('drained-and-saved','clean-stop');
    return {restart,checks,platformWarnings:external?0:1,code:0};
};
function proofFor(mode,build) {
    const model=selection(mode),expected=inventory(model,build);
    const data={mode,inventorySha256:receipt(expected)};
    if(mode==='authme-negative')return {...data,rejected:rejectionLabels};
    return {...data,plugins:selectedPlugins(model).map(p=>p.name),
        ...(model==='full-utility'?{forgeMods:Object.keys(utilityMods()).map(n=>path.basename(n))}:{}),
        authMeInventoryDependency:!guarded(model)?null:mode==='authme-legacy'?'PacketEvents':'ProtocolLib',
        starts:[summary(mode,false),summary(mode,true)]};
}
function buildHashes(probes=true) {
    // These two test-only JARs are built when their profiles are prepared.
    // A clean product build can omit them. Verify every copy that is present.
    return Object.fromEntries(names.filter(n=>probes||!n.startsWith('test-library-probe-')||
        fs.existsSync(file('build/'+n))).map(n=>
        [n,sha(fs.readFileSync(file((n===names[0]?'../build/':'build/')+n)))]));
}
function validateBuild(build) {
    assert.deepEqual(Object.keys(build).sort(),[...names].sort());
    for(const digest of Object.values(build))assert.match(digest,/^[0-9a-f]{64}$/);
    const index=json(file('../docs/results/v0.5.9/index.json'));
    assert.equal(index.version,versions.regionForge);
    assert.equal(index.cases.length,147,'Use a complete core report for the plugin release');
    assert.equal(build[names[0]],index.modSha256,'Core and plugin reports refer to different builds');
    const lines=fs.readFileSync(file('public-plugins.lock'),'utf8').split(/\r?\n/).filter(l=>l.startsWith('runtime '));
    assert.deepEqual(lines.sort(),selectedPlugins('full-stack').map(e=>['runtime',e.sha256,e.name,e.url].join(' ')).sort());
    const profilesDir='runtime-resources/META-INF/soil-profiles/';
    const auth=fs.readFileSync(file(profilesDir+'authme.properties'),'utf8').trim().split(/\r?\n/);
    const releases=['authme','authme-legacy'].map(mode=>selectedPlugins(mode).find(e=>e.name.startsWith('AuthMe-')));
    assert.deepEqual(auth.sort(),releases.map(e=>e.sha256+'='+e.name.toLowerCase().replace(/\.jar$/,'.lock')).sort());
    for(const [index,entry] of releases.entries()) {
        const lock=entry.name.toLowerCase().replace(/\.jar$/,'.lock');
        const libs=fs.readFileSync(file(profilesDir+lock),'utf8').trim().split(/\r?\n/).filter(l=>l.startsWith('runtime '));
        assert.equal(libs.length,index===0?39:34);
        assert.equal(new Set(libs.map(l=>l.split(' ')[2])).size,libs.length);
        for(const line of libs)assert.match(line,/^runtime [a-f0-9]{64} [A-Za-z0-9.+_-]+\.jar https:\/\/[^\s]+$/);
    }
}
const versions={minecraft:'1.20.1',forge:'47.4.32',java:17,regionForge:'0.5.9',pluginBridge:'0.1.5'};
function recordProfile(mode,dir,build) {
    const local=json(dir(mode,'common.json'));
    if(loadTrials.includes(mode)) {
        const {load}=local;
        delete local.load;
        validateLoad(load);
        // No names, passwords, timestamps or per-client command order in the public file.
        for(const pass of load)for(const sample of [pass.commands,pass.authentication])sample.sort((a,b)=>a-b);
        const results=recordEvidence(mode,local,dir,build);
        return {...results,load};
    }
    return recordEvidence(mode,local,dir,build);
}
function validateLoad(load) {
    assert.ok(Array.isArray(load)&&load.length===2);
    for(const [index,pass] of load.entries())verifyCrowd(pass,index===1);
}
function recordEvidence(mode,local,dir,build) {
    const parts=[...deployment];
    if(mode.startsWith('cmilib'))parts.push('test-library-probe-'+mode+'.jar');
    const expected=proofFor(mode,build);
    const {plugins,forgeMods,authMeInventoryDependency,...base}=expected;
    assert.deepEqual(local,{...base,build:Object.fromEntries(parts.map(name=>[name,build[name]]))});
    if(authMeInventoryDependency) for(const start of ['initial','restart']) {
        const log=fs.readFileSync(dir(mode,start+'.log'),'utf8');
        assert.ok(log.includes('protectInventory feature requires '+authMeInventoryDependency+'! Disabling it...'));
    }
    return expected;
}
// Recompute the complete fixture inventory independently of the live runner.
// The original guard used the same four pinned Forge mods; reuse their SHA-256 references.
function regressionFiles(fixture,build) {
    const files=inventory('essentials',build);
    for(const name of Object.keys(files))if(name.startsWith('plugins/'))delete files[name];
    for(const name of names.slice(5,11)) {
        if(name==='test-region-roundtrip.jar'&&fixture!=='regional')continue;
        files[(name===names[5]||name===names[6]?'mods/':'plugins/')+name]=build[name];
    }
    const classic=['common','guard','forgeperms','luckperms'].includes(fixture);
    for(const {name,type,sha256} of json(file('test/plugins.json'))) {
        const needed=type==='forge'?fixture==='forgeperms':
            name.startsWith('worldedit-bukkit-')?['worldedit','extras'].includes(fixture):
            name.startsWith('EssentialsX-')?fixture==='extras':
            name.startsWith('LuckPerms-')?['guard','luckperms'].includes(fixture):classic;
        if(!needed)continue;
        files[(type==='forge'?'mods/':name.startsWith('Expansion-')?'plugins/PlaceholderAPI/expansions/':'plugins/')+name]=sha256;
    }
    if(fixture==='guard')Object.assign(files,utilityMods());
    for(const sha of Object.values(files))assert.match(sha,/^[a-f0-9]{64}$/);
    return files;
}
function chunkResults(restart) {
    return {queued:5,shared:1,loading:0,retained:0,completed:4,timedOut:0,
        rejected:0,failed:0,released:4,releaseErrors:0,checked:restart?2:1,absent:1,reading:0};
}
function recordRegressions(runs,dir,build,archived=false) {
    const bridge={};
    const results=runs.map(([fixture,run])=>{
        const row=json(dir(fixture,'plugin-'+run+'.json'));
        if (fixture==='bridge') bridge[run]=row;
        return recordRegression(fixture,run,row,dir,build,archived);
    });
    if (!archived) verifyPlayerSaves(bridge.first,bridge.returning);
    return results;
}
function recordRegression(fixture,run,row,dir,build,archived) {
    const mode=fixture==='guard'?'luckperms':fixture;
    assert.equal(row.mode,mode);
    assert.equal(row.phase,['store','restore'].includes(run)?'group-'+run:'normal');
    assert.equal(row.returning,['returning','restore'].includes(run));
    assert.equal(row.code,0);
    assert.deepEqual(row.errors,[]);
    assert.equal(row.reason,undefined);
    assert.equal(row.checks,row.mark.length);
    for(const marker of ['WITNESS async-to-owner','Bukkit and Paper chat edits, cancellation and restricted viewers',
            'no permission or cancellation bypass'])assert.ok(row.mark.includes(marker),marker);
    let audience,registry,interactions;
    if (fixture==='bridge') {
        assert.equal(new Set(row.mark).size,row.mark.length,'duplicate bridge marker');
        const log=fs.readFileSync(dir(fixture,'plugin-'+run+'.log'),'utf8');
        audience=verifyAudience(row.viewerTrace,row.playerChat,log);
        if (!archived) {
            registry=verifyRegistry(row,log);
            interactions=verifyInteractions(row,log);
            verifyNativeChest(row.nativeChestProof,log);
            verifyNativeViewers(row.nativeViewersProof,log);
            verifyHopperPickup(row.hopperPickupProof,log);
            verifyHopperMove(row.hopperMoveProof,log);
            verifyBucket(row.bucketProof,log);
            verifyEntityUse(row.entityUseProof,log);
            verifyMove(row.moveProof,log);
            verifyEvents(row.eventProof,log);
        }
        for (const marker of ['solo recipient reset and unchanged filter excluded console',
                'oversized Bukkit, Paper and private changes stopped before delivery',
                'two-player Paper audience, renderer and console isolation',
                'previous player could not observe a new session attachment',
                'pending private render excluded the same account after reconnect',
                'broken and oversized renderer discarded before delivery, next message arrived',
                'WITNESS terrain calls returned','WITNESS terrain owner redirect and shared chunk',
                'WITNESS terrain event cancelled','SOIL_ASYNC_PROOF','all temporary chunk tickets released','SOIL_RETURN_PROOF'])
            assert.ok(row.mark.includes(marker),marker);
        assert.ok(row.mark.includes('WITNESS stored terrain '+(row.returning?'restored':'marked')));
        assert.ok(row.mark.includes('stored FULL terrain, absent region entry unchanged'));
        assert.deepEqual(row.asyncChunks,chunkResults(row.returning));
    }
    if (fixture==='worldedit') {
        const stages=['SOIL_EDIT_MIXED_READY','SOIL_EDIT_MIXED_KEPT'];
        assert.equal(new Set(row.mark).size,row.mark.length,'duplicate WorldEdit marker');
        assert.ok(row.mark.includes('saved WorldEdit gear, glass and unopened loot container'));
        assert.deepEqual(row.editedContainers,expectedEdit);
        assert.deepEqual(row.mark.filter(s=>s.startsWith('SOIL_EDIT_MIXED_')),stages);
        const raw=fs.readFileSync(dir(fixture,'plugin-'+run+'.log'),'utf8');
        assert.deepEqual([...raw.matchAll(/\[Server\] (SOIL_EDIT_MIXED_\w+)\r?$/gm)].map(m=>m[1]),stages);
    }
    const enabled=row.status.match(/Soil plugins (\d+[.]\d+[.]\d+) [|] enabled=\d+ failed=0\b/);
    assert.equal(enabled?.[1],versions.pluginBridge,fixture+' runtime version or failed plugin count');
    assert.deepEqual(row.sha256,regressionFiles(fixture,build),fixture+' installed files');
    if(fixture==='extras') {
        assert.deepEqual(row.bad,[knownPlatform]);
        assert.ok(row.mark.includes('WITNESS Essentials running and alias expanded'));
    } else assert.deepEqual(row.bad,[]);
    return {fixture,run,checks:row.checks,...(fixture==='bridge'?{chunks:row.asyncChunks,audience,...(registry?{registry,interactions}:{})}:{}),
        ...(fixture==='worldedit'?{editedContainers:row.editedContainers}:{}),
        inventorySha256:receipt(row.sha256),strictPass:row.bad.length===0,
        platformWarnings:row.bad.length,code:row.code};
}
function check(proof) {
    const {sha256:build,profiles:tested,authFailures,crowd,regressions,exampleBundles,...metadata}=proof;
    assert.deepEqual(metadata,versions);
    validateBuild(build);
    assert.deepEqual(tested,profiles.map(p=>proofFor(p,build)));
    assert.deepEqual(authFailures,proofFor('authme-negative',build));
    assert.ok(Array.isArray(crowd) && crowd.length===loadTrials.length);
    for(const [index,mode] of loadTrials.entries()) {
        const {load,...scenario}=crowd[index];
        assert.deepEqual(scenario,proofFor(mode,build));
        validateLoad(load);
        for(const pass of load) {
            for(const values of [pass.authentication,pass.commands])
                assert.ok(values.every((n,i)=>!i||values[i-1]<=n),'latency samples should be sorted');
            console.log('PASS',mode,pass.restart?'restart':'initial','authentication and command p50/p95/max ms',
                quantiles(pass.authentication),quantiles(pass.commands),
                '100-tick windows TPS',pass.windows.map(entry=>entry.rows[0].tps).join(', '));
        }
    }
    assert.notDeepEqual(crowd[0].load,crowd[1].load,'independent runs required');
    assert.equal(regressions.length,regression.length);
    regression.forEach(([fixture,run],i)=>{
        const {inventorySha256,checks,...row}=regressions[i];
        assert.equal(inventorySha256,receipt(regressionFiles(fixture,build)),fixture+' inventory');
        const expectedChecks={bridge:interactionChecks+(run==='returning'?85:84),default:60,external:60,regional:67,common:64,worldedit:68,extras:70,
            guard:run==='store'?93:86,forgeperms:run==='store'?100:93,luckperms:run==='store'?93:86};
        assert.equal(checks,expectedChecks[fixture],fixture+' '+run+' check count');
        assert.deepEqual(row,{fixture,run,...(fixture==='bridge'?{chunks:chunkResults(run==='returning'),
            audience:audienceCounts,registry:expectedRegistry(run==='returning'),interactions:expectedInteractions}:{}),
            ...(fixture==='worldedit'?{editedContainers:expectedEdit}:{}),
            strictPass:fixture!=='extras',platformWarnings:fixture==='extras'?1:0,code:0});
    });
    assert.equal(exampleBundles.length,2);
    for(let i=0;i<2;i++) {
        const {mode,handler,inventorySha256,checks,playerStopRefused,drained,dispatches,elapsedMs,code}=exampleBundles[i];
        assert.deepEqual(exampleBundles[i],{mode,handler,inventorySha256,checks,playerStopRefused,drained,dispatches,elapsedMs,code});
        assert.equal(mode,i===0?'forgeperms':'luckperms');
        assert.equal(handler,i===0?'luckperms:permission_handler':'soilplugins:bridge');
        assert.match(inventorySha256,/^[0-9a-f]{64}$/);
        assert.deepEqual(checks,[['initial',true,'UNSET','ALLOW'],['denied',false,i===0?'UNSET':'DENY','DENY'],
            ['removed',true,'UNSET','ALLOW']]);
        assert.ok(playerStopRefused===true&&drained===true&&dispatches===1&&code===0);
        assert.ok(Number.isSafeInteger(elapsedMs)&&elapsedMs>=3000&&elapsedMs<45000);
    }
    const starts=tested.flatMap(p=>p.starts);
    console.log('PASS',tested.length,'profiles,',starts.length,'starts,',starts.reduce((n,s)=>n+s.checks.length,0),
        'milestones,',starts.reduce((n,s)=>n+s.platformWarnings,0),'upstream platform warnings,',
        rejectionLabels.length,'refused starts,',regressions.length,'regressions (one legacy warning)');
}

// A targeted checkpoint is separate from the full release report. Derive
// it from both real starts, reusing the inventory, audience and log checks.
function checkpoint(args) {
    const target=file('../docs/results/v0.5.9-o-plugins.json');
    const artifacts=[...deployment,...names.slice(5,11).filter(n=>n!=='test-region-roundtrip.jar')];
    const runs=[['bridge','first'],['bridge','returning']];
    const record=args[0]==='--record-snapshot';
    assert.equal(args.length,record?3:1,'Expected --check-snapshot or --record-snapshot <bridge> <full-utility>');
    let proof;
    if(record) {
        const roots={bridge:fs.realpathSync(args[1]),'full-utility':fs.realpathSync(args[2])};
        assert.notEqual(roots.bridge,roots['full-utility']);
        function dir(mode,name) {
            const root=roots[mode];
            const marker=path.join(root,'.regionforge-test-only');
            assert.equal(fs.realpathSync(marker),marker);
            assert.equal(fs.readFileSync(marker,'utf8').trim(),'Disposable test server.');
            const local=mode==='bridge'?name.replace('plugin-first.','plugin-initial.').replace('plugin-returning.','plugin-restart.'):name;
            const entry=path.join(root,'test-results',local);
            assert.equal(fs.realpathSync(entry),entry);
            return entry;
        }
        const build=Object.fromEntries(artifacts.map(n=>[n,sha(fs.readFileSync(file((n===names[0]?'../build/':'build/')+n)))]));
        proof={...versions,sha256:build,profile:recordProfile('full-utility',dir,build),
            regressions:recordRegressions(runs,dir,build,true)};
    } else proof=json(target);
    const build=proof.sha256;
    assert.deepEqual(Object.keys(build).sort(),artifacts.sort());
    for(const digest of Object.values(build))assert.match(digest,/^[0-9a-f]{64}$/);
    assert.equal(receipt(build),'1b6982829946b2e89160feee688ddfb206ecf1252338f804b83f5fbe972327be');
    const inventorySha256=receipt(regressionFiles('bridge',build));
    assert.deepEqual(proof,{...versions,sha256:build,profile:proofFor('full-utility',build),
        regressions:runs.map(([fixture,run])=>({fixture,run,checks:74,chunks:chunkResults(run==='returning'),
            audience:audienceCounts,inventorySha256,strictPass:true,platformWarnings:0,code:0}))});
    if(record)fs.writeFileSync(target,JSON.stringify(proof,null,2)+'\n',{flag:'wx'});
    console.log('PASS development build O, bridge and full-utility, initial and restart. Full plugin suite not implied.');
}

async function releaseReport(args) {
    const inspect=args[0]==='--inspect';
    if(args[0]==='--record'||inspect) {
        assert.equal(args.length,2,'Expected parent directory of r-<profile> disposable fixtures');
        const parent=fs.realpathSync(args[1]);
        function dir(mode,name) {
            const root=path.join(parent,'r-'+mode);
            assert.equal(fs.realpathSync(root),root);
            assert.equal(fs.readFileSync(path.join(root,'.regionforge-test-only'),'utf8').trim(),'Disposable test server.');
            const entry=path.join(root,'test-results',name);
            assert.equal(fs.realpathSync(entry),entry);
            return entry;
        }
        const build=buildHashes();
        // Re-open the stopped disposable saves when collecting evidence. The
        // public --check path needs neither the NBT package nor private worlds.
        const {openTestSave}=await import('../../test/integration/anvil.mjs');
        const saved=profile=>openTestSave(path.join(parent,'r-'+profile),'world').read('','region',0,0);
        verifyEditedContainers(saved('worldedit'));
        verifySealedLoot(saved('bridge'),13,82,3);
        const output={...versions,sha256:build,profiles:profiles.map(p=>recordProfile(p,dir,build)),
            crowd:loadTrials.map(mode=>recordProfile(mode,dir,build)),
            authFailures:recordProfile(extras[0],dir,build),regressions:recordRegressions(regression,dir,build),
            exampleBundles:extras.slice(1).map(f=>json(dir(f,'examples.json')))};
        check(output);
        if(inspect) {
            const published=json(target);
            check(published);
            const comparable=run=>({...run,crowd:run.crowd.map(({load,...scenario})=>scenario),
                exampleBundles:run.exampleBundles.map(row=>({...row,elapsedMs:0}))});
            assert.deepEqual(comparable(output),comparable(published));
            console.log('PASS local results match the published summaries, excluding measured timings, checked independently');
        } else fs.writeFileSync(target,JSON.stringify(output,null,2)+'\n');
    } else {
        assert.ok(args[0]==='--check' && (args.length===1||(args.length===2&&args[1]==='--build')),
            'Use --check [--build], --inspect <parent> or --record <parent>');
        const proof=json(target);
        check(proof);
        if(args[1]==='--build') {
            for(const [name,value] of Object.entries(buildHashes(false)))assert.equal(proof.sha256[name],value,name);
            console.log('PASS release build and regression fixture hashes');
        }
    }
    const bundle=spawnSync(process.execPath,[file('test/bundle.mjs'),'--check'],{stdio:'inherit',windowsHide:true});
    if(bundle.error)throw bundle.error;
    assert.equal(bundle.status,0);
}

const args=process.argv.slice(2);
if(args[0]==='--record-snapshot'||args[0]==='--check-snapshot')checkpoint(args);
else await releaseReport(args);

// Bind the published evidence and report to the exact binaries used by the tests.
// --check works from an extracted source archive without game files or a network.
import fs from 'node:fs';
import path from 'node:path';
import assert from 'node:assert/strict';
import crypto from 'node:crypto';
import {spawnSync} from 'node:child_process';
import {cases} from '../test/integration/cases.mjs';
import {verifyDrops} from '../test/integration/drop-proof.mjs';
import {checkStepWindow} from '../test/integration/step-proof.mjs';
import {reportModel} from './report-model.mjs';
import {validationData} from './validation-data.mjs';
import {verifyHealth} from '../test/integration/tick-health.mjs';
import {checkStorageCase} from './storage-cases.mjs';
const output='docs/results/v0.5.9', mod='regionforge-1.20.1-0.5.9.jar';
const json=p=>JSON.parse(fs.readFileSync(p,'utf8'));
const encode=o=>JSON.stringify(o,null,2)+'\n';
const digest=b=>crypto.createHash('sha256').update(b).digest('hex');
const hash=p=>digest(fs.readFileSync(p));
const report='docs/BENCHMARK.html', indexFile=path.join(output,'index.json');
const [action='--check',work='.work',prefix='r59',...override]=process.argv.slice(2);
assert.ok(['--collect','--partial','--check','--render','--check-snapshot'].includes(action),'Unknown report action');

// A hash authenticates the payload only relative to this index. Match the
// metadata against the actual suite too, including individual rerun prefixes.
function verifyPlan(test){
    const {sha256,...fields}=test;
    assert.match(sha256,/^[a-f0-9]{64}$/);
    assert.ok(Array.isArray(fields.args));
    const arg=fields.args[fields.script==='verify'||fields.script==='benchmark'?1:0];
    assert.ok(typeof arg==='string'&&arg.endsWith('-'+fields.id),'Unexpected profile ID');
    const prefix=arg.slice(0,-fields.id.length-1);
    assert.match(prefix,/^[a-z0-9-]{1,30}$/);
    const plan=cases(prefix).find(t=>t.id===fields.id);
    assert.ok(plan);
    if(plan.script==='benchmark')plan.audit='machines';
    assert.deepEqual(fields,plan);
}

function validate(test,r,meta){
    const name=test.id;
    if(test.mode==='baseline')assert.equal(Object.keys(r.sha256).length,0);
    else assert.equal(typeof r.sha256==='string'?r.sha256:r.sha256[mod],meta.modSha256,name+' binary');
    if(['v2-probe','v2-api','v2-scope','v2-noentity','v2-noblock','v2-machine','packet-guard','v2-immediate'].includes(test.fixture))assert.equal(r.sha256['regionforgeprobe.jar'],meta.probeSha256,name+' probe');
    if(r.setupSha256)assert.equal(r.setupSha256,meta.setupSha256);
    if(r.mode)assert.equal(r.mode,test.mode,name);
    if(r.world)assert.equal(r.world,test.world,name);
    if(test.audit) {
        assert.equal(r.anvil?.passed,true,name+' Anvil');
        assert.equal(r.anvil.world,test.world);
        if(test.audit==='remote'){
            const a=r.anvil.dimensions.overworld;
            assert.equal(a.emeralds,2080);
            assert.equal(a.barrels+a.items,128);
            assert.equal(a.inventoryDigest,'20a7ec84684f7fe124cb3727d049734ab0b7da2f52fcafbcef989ecfd91e870b');
        }
        if(test.audit==='live'||test.audit==='isolation')assert.equal(r.anvil.apples,64);
        if(test.audit==='regional')assert.equal(r.anvil.unique,r.aiMobs);
        if(test.audit==='clients')for(const v of Object.values(r.anvil.dimensions))assert.equal(v.living+v.unique+v.ai,192);
        if(test.audit==='machines'){
            assert.equal(r.anvil.furnaces,r.phases.at(-1).count);
            assert.equal(r.anvil.ore+r.anvil.ingots,r.anvil.furnaces*64);
            assert.ok(r.anvil.steps>=r.anvil.ingots*200&&r.anvil.steps<(r.anvil.ingots+r.anvil.furnaces)*200);
            assert.equal(r.anvil.files,12);
            for(const groups of Object.values(r.anvil.dimensions)){
                assert.equal(groups.length,4);
                for(const g of groups)assert.ok(g.count===r.machinesPerGroup&&g.minSteps>=200&&g.maxSteps>=g.minSteps);
            }
        }
    }
    const first=r.runs?.[0], next=r.runs?.[1];
    const probes=test.mode==='probe';
    switch(test.script){
    case 'packing':
    case 'arrivals':
    case 'tick-index':
    case 'autosave':
        checkStorageCase(test.script,test.mode,r);
        break;
    case 'cpu': {
        const active=test.mode==='auto';
        assert.equal(r.runs.length,1);
        assert.equal(r.mods.length,active?1:2);
        assert.deepEqual(first.phases.map(p=>p.policy),active?['auto','safe','off','auto']:['auto']);
        for(const {policy,updates,workers,windows} of first.phases) {
            assert.equal(workers,4);
            assert.ok(Number.isSafeInteger(updates)&&updates>=0);
            assert.equal(updates>0,active&&policy==='auto');
            assert.deepEqual(windows.map(w=>w.targetSeconds),[5,60]);
            for(const w of windows) {
                assert.ok(Number.isSafeInteger(w.samples)&&w.samples>0&&w.samples<=w.targetSeconds);
                assert.ok(Number.isSafeInteger(w.elapsedMs)&&w.elapsedMs>=5000&&w.elapsedMs>=w.samples*1000);
                assert.ok(w.mainCores>0&&w.mainCores<=1.04&&w.jvmCores>0);
                let sum=w.mainCores;
                for(const role of ['region','clock','dimension','decode']){
                    const cores=w[role+'Cores'];
                    assert.ok(cores>=0&&cores<=4.08);
                    sum+=cores;
                }
                assert.ok(w.jvmCores+.1>=sum);
            }
            assert.ok(windows[1].elapsedMs>=windows[0].elapsedMs);
        }
        if(active){
            assert.ok(first.phases.some(p=>p.policy==='auto'&&p.windows[0].regionCores>0));
            assert.ok(first.phases.at(-1).windows[1].elapsedMs>=60000);
        }
        break;
    }
    case 'modes': {
        assert.equal(r.runs.length,1);
        assert.equal(r.mods.length,test.mode==='create'?10:2);
        assert.deepEqual(first.rounds,['auto','safe','auto'].map(policy=>({policy,stopped:2,refused:2})));
        assert.equal(first.disabled,2);
        assert.equal(first.commits,2);
        assert.equal(first.results,10);
        assert.equal(first.pending,0);
        assert.deepEqual(first.cancel,{calls:1,controlSteps:4,writes:1,owner:true});
        break;
    }
    case 'palette': {
        assert.equal(r.runs.length,2);
        assert.equal(r.mods.length,test.mode==='guard'?2:test.mode==='baseline'?0:1);
        assert.equal(r.policy?.includes('section-palette-counts=false')??false,test.mode==='disabled');
        const prepared=test.mode==='auto'&&!['prepared-off','prepared-direct'].includes(test.id);
        for(const [name,key]of [['prepared-off','prepare-section-counts'],['prepared-direct','parallel-chunk-reads']])
            assert.equal(r.policy?.includes(key+'=false')??false,test.id===name);
        const stockHeight=test.id==='heightmaps-off';
        const heightEnabled=['auto','disabled'].includes(test.mode)&&!stockHeight;
        assert.equal(r.policy?.includes('skip-stored-heightmaps=false')??false,stockHeight);
        assert.equal(r.runs[0].heightDigest,r.runs[1].heightDigest);
        for(const [i,row]of r.runs.entries()){
            assert.equal(row.reload,i===1);
            assert.deepEqual([row.columns,row.wide,row.fluids,row.positions],[272,320,8,600]);
            assert.equal(row.heightMaps,64);
            if(i===1)assert.ok(Number.isSafeInteger(row.airMaps)&&row.airMaps>=256&&row.airMaps%2===0);
            assert.match(row.heightDigest,/^[0-9a-f]{64}$/);
            if(test.mode==='baseline')continue;
            for(const key of ['heightSkips','heightRequests','heightAirChecked','heightAir']){
                assert.ok(Number.isSafeInteger(row[key])&&row[key]>=0);
                if(!heightEnabled)assert.equal(row[key],0);
                else if(i===1)assert.ok(row[key]>=8);
            }
            assert.ok(row.heightAirChecked<=128);
            if(row.heightAir>0)assert.equal(row.heightAirChecked,128);
            if(i===1&&heightEnabled)assert.ok(row.heightAirChecked===128&&row.heightAir>0);
            for(const key of ['preparedPeak','preparedChecked','preparedOffered','preparedMatches','preparedUsed','preparedMisses','preparedErrors']){
                const n=row[key];
                assert.ok(Number.isSafeInteger(n)&&n>=0,key);
                if(!prepared||key==='preparedErrors')assert.equal(n,0,key);
            }
            assert.ok(row.preparedPeak<=4 && (row.preparedOffered===0 || row.preparedPeak>0));
            assert.ok(row.preparedChecked<=128&&row.preparedUsed<=row.paletteFast&&
                row.preparedMatches>=row.preparedChecked+row.preparedUsed);
            if(row.preparedUsed>0)assert.equal(row.preparedChecked,128);
            if(prepared&&i===1)assert.ok(row.preparedUsed>=64&&row.preparedOffered>0);
            for(const key of ['paletteChecked','paletteFast','paletteKeys','paletteFallback']){
                assert.ok(Number.isSafeInteger(row[key])&&row[key]>=0);
                if(test.mode!=='auto')assert.equal(row[key],0);
            }
            assert.ok(row.paletteChecked<=128 && row.paletteFast<=row.paletteKeys && row.paletteKeys<=64*row.paletteFast);
            if(row.paletteFast>0)assert.equal(row.paletteChecked,128);
            if(i===1&&test.mode==='auto')assert.ok(row.paletteChecked===128&&row.paletteFast>=64&&row.paletteFallback>=4);
        }
        break;
    }
    case 'drybox': {
        const auto=test.mode==='auto';
        assert.equal(r.runs.length,1);
        assert.equal(r.mods.length,test.mode==='guard'?2:test.mode==='baseline'?0:1);
        assert.equal(r.policy?.includes('dry-section-filter=false')??false,test.mode==='disabled');
        assert.deepEqual(first.rounds.map(p=>p.policy),auto?['auto','safe','off','auto']:['auto']);
        const state={feet:4,top:4,edge:4,slab:4,control:32};
        for(const p of first.rounds) {
            assert.deepEqual(p.before,state);assert.deepEqual(p.after,state);
            assert.equal(p.topDry,4);assert.equal(p.topWet,4);
            if(test.mode==='baseline')continue;
            assert.equal(p.checked,auto?128:0);
            for(const k of ['dryVolumes','dryRegional','dryFallback','dryBlocks','wetFallback','animalTicks'])
                assert.ok(Number.isSafeInteger(p[k])&&p[k]>=0);
            assert.equal(p.animalTicks>0,p.policy==='auto'&&test.mode!=='guard');
            assert.ok(p.dryRegional<=p.dryVolumes&&p.dryBlocks>=p.dryVolumes&&p.dryBlocks<=36*p.dryVolumes);
            assert.ok(p.wetFallback<=p.dryFallback);
            if(auto&&p.policy==='auto')assert.ok(p.dryRegional>=32&&p.wetFallback>=16);
            else assert.equal(p.dryVolumes+p.dryFallback,0);
        }
        break;
    }
    case 'borders': {
        const auto=test.mode==='auto';
        assert.equal(r.runs.length,1);
        assert.equal(r.mods.length,test.mode==='guard'?2:test.mode==='baseline'?0:1);
        assert.equal(r.policy?.includes('chunk-border-search=false')??false,test.mode==='disabled');
        assert.equal(first.pens,4);
        assert.deepEqual(first.rounds.map(p=>p.policy),auto?['auto','safe','off','auto']:['auto']);
        for(const p of first.rounds) {
            assert.deepEqual([p.landed,p.repeat,p.oneCorner,p.fell,p.wall,p.fence],[68,68,4,4,4,4]);
            if(test.mode==='baseline')continue;
            const enabled=auto&&p.policy==='auto';
            assert.equal(p.animalTicks>0,p.policy==='auto'&&test.mode!=='guard');
            for(const key of ['movement','support']){
                const n=p[key+'Border'],fallback=p[key+'FenceFallback'];
                assert.equal(p[key+'BorderVerified'],auto?128:0);
                assert.ok(Number.isSafeInteger(n)&&Number.isSafeInteger(fallback)&&fallback>=0);
                if(enabled)assert.ok(n>=(key==='movement'?64:32)&&fallback>0);
                else assert.equal(n,0);
            }
        }
        break;
    }
    case 'sweep': {
        const auto=test.mode==='auto';
        assert.equal(r.runs.length,1);
        assert.equal(r.mods.length,test.mode==='guard'?2:test.mode==='baseline'?0:1);
        assert.equal(r.policy?.includes('movement-block-search=false')??false,test.mode==='disabled');
        assert.equal(first.pens,4);
        assert.deepEqual(first.counts,{east:16,west:16,south:16,north:16,seam:4,slab:4,fence:4,trapdoor:4});
        assert.deepEqual(first.rounds.map(p=>p.policy),auto?['auto','safe','off','auto']:['auto']);
        for(const p of first.rounds) {
            assert.equal(p.contacts,80);
            assert.equal(p.repeat,80);
            if(test.mode==='baseline')continue;
            assert.equal(p.verified,auto?128:0);
            for(const k of ['movementFast','movementRegional','movementFallback','movementEmpty','animalTicks'])
                assert.ok(Number.isSafeInteger(p[k])&&p[k]>=0);
            assert.equal(p.animalTicks>0,p.policy==='auto'&&test.mode!=='guard');
            assert.ok(p.movementRegional<=p.movementFast&&p.movementEmpty<=p.movementFast);
            if(auto&&p.policy==='auto')assert.ok(p.movementRegional>=64&&p.movementFallback>0);
            else assert.equal(p.movementFast+p.movementFallback,0);
        }
        break;
    }
    case 'watch': {
        const enabled=test.mode==='auto';
        assert.equal(r.runs.length,1);
        assert.equal(r.mods.length,test.mode==='guard'?2:test.mode==='baseline'?0:1);
        assert.equal(r.policy?.includes('chunk-watch-delta=false')??false,test.mode==='disabled');
        assert.equal(first.players,2);
        assert.equal(first.initial,218);
        assert.deepEqual(first.rounds.map(p=>p.policy),enabled?['auto','safe','off','auto']:['auto']);
        for(const p of first.rounds) {
            const active=enabled&&p.policy==='auto';
            assert.equal(p.steps,20);
            assert.equal(p.packets,1072);
            assert.equal(p.watchShifted,active?32:0);
            assert.equal(p.watchChanged,active?896:0);
            assert.ok(Number.isSafeInteger(p.watchStayed)&&(active?p.watchStayed>=4:p.watchStayed===0));
            assert.equal(p.watchSkipped,p.watchStayed*121+(active?3520:0));
        }
        break;
    }
    case 'support': {
        const active=test.mode==='auto';
        assert.equal(r.runs.length,1);
        assert.equal(r.mods.length,test.mode==='guard'?2:test.mode==='baseline'?0:1);
        assert.equal(r.policy?.includes('supporting-block-search=false')??false,test.mode==='disabled');
        assert.deepEqual(first.rounds.map(p=>p.policy),active?['auto','safe','off','auto']:['auto']);
        const observed={plain:32,equal:4,drop:4,edge:4,slab:4,fence:4};
        const height={plain:97000,equal:97000,drop:97000,edge:97000,slab:97500,fence:98500};
        for(const p of first.rounds){
            assert.deepEqual(p.before,{observed,height});
            assert.deepEqual(p.after,{observed,height:{...height,drop:96000}});
            if(test.mode==='baseline')continue;
            assert.equal(p.checked,active?128:0);
            for(const key of ['supportFast','supportRegional','supportFallback','animalTicks'])
                assert.ok(Number.isSafeInteger(p[key])&&p[key]>=0);
            assert.equal(p.animalTicks>0,p.policy==='auto'&&test.mode!=='guard');
            assert.ok(p.supportRegional<=p.supportFast);
            if(active&&p.policy==='auto')assert.ok(p.supportRegional>=32&&p.supportFallback>0);
            else assert.equal(p.supportFast+p.supportFallback,0);
        }
        break;
    }
    case 'fluids': {
        const active=test.mode==='auto';
        assert.equal(r.runs.length,1);
        assert.equal(r.mods.length,test.mode==='guard'?2:test.mode==='baseline'?0:1);
        assert.equal(r.policy?.includes('empty-fluid-finish=false')??false,test.mode==='disabled');
        assert.deepEqual(first.rounds.map(p=>p.policy),active?['auto','safe','off','auto']:['auto']);
        const all={AIR:24,DRY:4,WET:4,SLAB:4,HOT:4};
        for(const p of first.rounds){
            assert.deepEqual(p.before,all);
            assert.deepEqual(p.after,all);
            if(test.mode==='baseline')continue;
            for(const key of ['dryFinishes','regionalDry','animalTicks'])
                assert.ok(Number.isSafeInteger(p[key])&&p[key]>=0);
            assert.equal(p.animalTicks>0,p.policy==='auto'&&test.mode!=='guard');
            assert.ok(p.regionalDry<=p.dryFinishes);
            if(active&&p.policy==='auto')assert.ok(p.regionalDry>=24);
            else assert.equal(p.dryFinishes,0);
        }
        break;
    }
    case 'walkers': {
        const active=test.mode==='auto';
        assert.equal(r.runs.length,1);
        assert.equal(first.players,4);
        assert.equal(first.errors,0);
        assert.equal(r.mods.length,test.mode==='guard'?2:test.mode==='baseline'?0:1);
        assert.equal(r.policy?.includes('walk-neighbour-filter=false')??false,test.mode==='disabled');
        assert.deepEqual(first.rounds.map(p=>[p.policy,p.edge]),active?
            [['auto',false],['safe',true],['off',false],['auto',true]]:[['auto',false],['auto',true]]);
        for(const [i,p] of first.rounds.entries()){
            assert.equal(p.arrivals,4);
            if(test.mode==='baseline')continue;
            for(const key of ['walkVerified','walkFast','walkRegional','walkFallback','animalTicks'])
                assert.ok(Number.isSafeInteger(p[key])&&p[key]>=0);
            assert.equal(p.animalTicks>0,p.policy==='auto'&&test.mode!=='guard');
            assert.equal(p.walkVerified,active&&i===0?128:0);
            assert.ok(p.walkRegional<=p.walkFast);
            if(active&&p.policy==='auto'){
                assert.ok(p.walkRegional>0);
                if(p.edge)assert.ok(p.walkFallback>0);
            }else assert.equal(p.walkFast+p.walkRegional+p.walkFallback,0);
        }
        break;
    }
    case 'spawning': {
        const active=test.mode==='auto';
        assert.equal(r.runs.length,1);
        assert.equal(first.errors,0);
        assert.equal(r.mods.length,test.mode==='guard'?2:1);
        if(test.args.includes('--caps')){
            assert.equal(r.policy?.includes('local-mob-cap-scan=false')??false,test.mode==='disabled');
            const tables=test.mode!=='guard'&&!test.args.includes('--no-tables');
            assert.equal(first.noTables,test.args.includes('--no-tables'));
            assert.equal(r.policy?.includes('reuse-spawn-tables=false')??false,first.noTables);
            assert.equal(first.visits,test.mode==='guard'?5:0);
            assert.deepEqual(first.tablePhases.map(p=>p.policy),['auto','safe','off','auto']);
            for(const {policy,before,after}of first.tablePhases){
                for(const {verified,reused,nonempty} of [before,after]){
                    for(const v of [verified,reused,nonempty])assert(Number.isSafeInteger(v)&&v>=0);
                    assert(verified<=128&&nonempty<=reused);
                    if(!tables)assert.equal(verified+reused+nonempty,0);
                }
                if(tables&&policy==='auto'){
                    assert.equal(after.verified,128);
                    assert(after.nonempty>0&&after.reused>=before.reused);
                }else assert.deepEqual(after,before);
            }
            assert.equal(first.serial,test.args.includes('--serial'));
            assert.equal(r.policy?.includes('parallel-dimensions=off')??false,first.serial);
            assert(first.spawned&&first.reconnected===1);
            assert.equal(first.overworld.worker,0);
            if(active&&!first.serial)assert(first.nether.worker>=128);
            else assert.equal(first.nether.worker,0);
            assert(first.nether.worker<=first.nether.allowed+first.nether.denied);
            assert.deepEqual(first.phases.map(p=>p.policy),['auto','safe','off','auto']);
            let previous=0;
            for(const {policy,before,after} of first.phases){
                for(const {allowed,denied,verified,worker} of [before,after]){
                    for(const v of [allowed,denied,verified,worker])assert(Number.isSafeInteger(v)&&v>=0);
                    assert(verified<=128&&allowed>=previous&&worker<=allowed+denied);
                    if(first.serial||!active)assert.equal(worker,0);
                    previous=allowed;
                }
                if(active && policy==='auto'){
                    assert.equal(after.verified,128);
                    assert(after.allowed>before.allowed+128 && after.denied>=before.denied);
                }else assert.deepEqual(after,before);
                if(!active)assert.deepEqual(after,{verified:0,allowed:0,denied:0,worker:0});
            }
            break;
        }
        assert.equal(r.policy?.includes('spawn-player-filter=false')??false,test.mode==='disabled');
        assert.ok(Number.isSafeInteger(first.builds));
        if(active)assert.ok(first.builds>=4);
        else assert.equal(first.builds,0);
        assert.deepEqual(first.rounds.map(p=>[p.label,p.policy,...p.counts]),[
            ['inside','auto',3,1],['edge','auto',2,1],['spectator','auto',1,1],
            ['negative','auto',2,1],['west-edge','auto',1,1],['far','auto',1,2],
            ['serial','safe',2,1],['off','off',1,2],['resume','auto',1,2],
            ['three','auto',1,1],['rejoin','auto',2,1],['nether','auto',1,1],['return','auto',2,2]
        ]);
        for(const p of first.rounds){
            const on=active && p.policy==='auto' && !['three','nether'].includes(p.label);
            for(const name of ['spawnAny','spawnLists','spawnExcluded']){
                assert.ok(Number.isSafeInteger(p[name]));
                if(on)assert.ok(p[name]>=(name==='spawnLists'?2:1));
                else assert.equal(p[name],0);
            }
        }
        break;
    }
    case 'viewers': {
        const on=test.mode==='auto';
        assert.equal(r.runs.length,1);
        assert.equal(first.errors,0);
        assert.equal(first.reconnected,1);
        if(test.mode==='disabled')assert.ok(r.policy.includes('tracking-window=false'));
        assert.deepEqual(first.rounds.map(p=>p.policy),['auto','safe','auto','off','auto','auto']);
        assert.deepEqual(first.rounds.map(p=>p.locations),[[0,1,2,0],[2,0,1,2],[1,1,0,0],[0,2,2,1],[2,1,0,2],[1,0,2,1]]);
        for(const p of first.rounds){
            assert.deepEqual(p.visible,[36,36,36,36]);
            assert.ok(Number.isSafeInteger(p.absent)&&p.absent>=0);
            assert.equal(p.absent>0,on&&p.policy==='auto');
        }
        break;
    }
    case 'steps': {
        assert.equal(r.runs.length,1);
        assert.equal(r.mods.length,2);
        assert.equal(r.policy?.includes('trusted-mods=regionforgeprobe')??false,probes);
        const batched=name!=='steps-immediate';
        checkStepWindow(first.idle,probes,false);
        assert.equal(r.policy?.includes('owner-batching=false')??false,!batched);
        assert.deepEqual(first.cases.map(c=>[c.policy,c.action]),[
            ['auto','start'],['auto','cancel'],['safe','start'],['off','start'],['auto','start']]);
        for(const c of first.cases){
            const parallel=probes&&c.policy==='auto';
            assert.equal(c.positions,16);
            assert.equal(c.workers,parallel?16:0);
            assert.equal(c.errors,0);
            assert.ok(Number.isSafeInteger(c.handoffs));
            assert.equal(c.batched,batched);
            assert.ok(Number.isSafeInteger(c.rounds)&&c.rounds>=0&&c.rounds<=c.handoffs);
            assert.ok(Number.isSafeInteger(c.peak)&&c.peak>=0&&c.peak<=4&&c.peak*c.rounds>=c.handoffs);
            assert.equal(c.stepAndAmbient,checkStepWindow(c,parallel,true));
        }
        break;
    }
    case 'pages': {
        assert.equal(r.runs.length,2);
        assert.equal(first.reloaded,true);
        assert.equal(first.obsidian,2);
        assert.equal(first.waterlogged,2);
        assert.deepEqual(next,{reopened:true,updated:true});
        if(test.mode==='disabled')assert.ok(r.policy.includes('block-page-cache=false'));
        const expanded=test.id==='pages-expanded',limit=expanded?2048:512;
        if(expanded)assert.ok(r.policy.includes('expanded-block-cache=true'));
        if(['pages-pressure','pages-fifo','pages-expanded'].includes(test.id)){
            assert.equal(first.load.limit,limit);
            const {scanned,fifo,start,end}=first.load;
            assert.equal(scanned,640);
            assert.equal(fifo,test.id==='pages-fifo');
            if(fifo)assert.ok(r.policy.includes('protect-hot-pages=false'));
            for(const a of [start,end]){
                assert.equal(a.length,4);
                assert.ok(a.every(n=>Number.isSafeInteger(n)&&n>=0));
                assert.ok(a[0]>=a[1]+a[3]&&a[3]<=limit);
            }
            assert.ok(end[0]-start[0]>=512);
            if(expanded)assert.ok(end[3]>512);
            else {
                assert.ok(end[1]>start[1]);
                if(fifo)assert.equal(end[2]+start[2],0);else assert.ok(end[2]>start[2]);
            }
        } else assert.equal(first.load,undefined);
        if(test.mode==='guard')assert.equal(r.mods.length,9);
        const states=test.mode==='auto'?['auto','safe','off','auto']:[test.mode];
        assert.deepEqual(first.phases.map(p=>p.phase),states);
        for(const p of first.phases){
            assert.equal(p.mutations,64);
            for(const a of [p.before,p.stats,p.after]){
                assert.equal(a.length,3);
                assert.ok(a.every(k=>Number.isSafeInteger(k)&&k>=0));
                assert.ok(a[0]>=a[1]&&a[1]>=a[2]&&a[1]<=limit);
            }
            if(p.phase==='auto')assert.ok(p.stats[2]>=2);
            else {assert.equal(p.before[0],p.after[0]);assert.equal(p.before[1]+p.stats[1]+p.after[1],0);}
        }
        break;
    }
    case 'blockjobs': {
        const create=test.mode==='create';
        assert.equal(r.mods.length,create?10:2);
        assert.ok(!r.policy?.some(l=>/^(trusted-mods|reviewed-mods[.][a-z]+)=.+$/.test(l)));
        if(test.mode==='disabled'){
            assert.ok(r.policy.includes('block-entity-clocks=false'));
            assert.deepEqual(r.runs,[{stopped:2,entityClocks:true}]);
            break;
        }
        if(create){
            assert.ok(r.policy.includes('compatibility-profile=strict'));
            assert.ok(r.mods.some(f=>f.startsWith('create-')));
        }
        assert.equal(r.runs.length,2);
        assert.equal(first.heldCommits,4);
        assert.equal(first.offOwnerRejected,true);
        assert.ok(first.staleReturns>=1);
        assert.deepEqual([first.retired,first.errors],[3,2]);
        const n={far:8,timerchain:4,nested:3,dimension:5,rebound:6,timercheck:7};
        const successful=Object.fromEntries(Object.keys(n).map(k=>[k,'COMMITTED']));
        assert.deepEqual(first.outcomes,{...successful,stall:'STALE',retired:'UNLOADED',unload:'STALE',
                cancelled:'CANCELLED',switch:'STOPPED',whileoff:'STOPPED',badstep:'THREW',badcommit:'THREW'});
        assert.equal(first.commits.length,6);
        assert.deepEqual(Object.fromEntries(first.commits.map(([id,k])=>[id,k])),n);
        for(const [id,,type] of first.commits)
            assert.equal(type,create&&['rebound','timercheck'].includes(id)?'CreativeMotorBlockEntity':'BarrelBlockEntity');
        assert.deepEqual(next,{reopened:true,replayed:0,emeralds:create?20:33,drive:create});
        break;
    }
    case 'packets': {
        const states=test.mode==='auto'?['auto','safe','off','auto']:[test.mode,test.mode];
        if(['auto','guard'].includes(test.mode))assert.ok(r.policy.includes('fast-packet-compression=true'));
        if(test.mode==='guard')assert.ok(!r.policy.some(row=>/^(trusted-mods|reviewed-mods[.][a-z]+)=.+$/.test(row)));
        if(test.mode==='disabled'){
            assert.ok(!r.policy?.includes('fast-packet-compression=true'));
            assert.ok(r.policy.includes('center-first-transfers=false'));
        }
        assert.equal(r.runs.length,1);
        assert.equal(first.players,2);
        assert.deepEqual(first.verified,[4*states.length,4*states.length]);
        assert.ok(first.chunks.length===2&&first.chunks.every(n=>Number.isSafeInteger(n)&&n>states.length));
        assert.deepEqual(first.proof.map(p=>p.option),states);
        for(const [i,p] of first.proof.entries()){
            assert.equal(p.chunk,i%2?-32:32);
            assert.deepEqual([p.transfers,p.visits],p.option==='auto'?[2,218]:[0,0]);
            assert.deepEqual(p.counts,Array(2).fill([109,i?109:0,p.option==='auto'?1:55]));
            assert.ok(Number.isSafeInteger(p.packets)&&Number.isSafeInteger(p.bytes));
            if(p.option==='auto'){
                assert.ok(p.packets>=4&&p.bytes>=2*(12000+17408));
                assert.ok(p.bytes>=p.packets*8192&&p.bytes<=p.packets*524288);
            }else assert.deepEqual([p.packets,p.bytes],[0,0]);
        }
        break;
    }
    case 'sections': {
        const ids=[0,1,2,3,4,5,6,7];
        const states=test.mode==='auto'?['auto','safe','off','auto']:[test.mode];
        const expected=states.flatMap(()=>[ids,[0],[0,1,2],ids,[]]);
        expected.push(ids.filter(id=>id!==2),ids,ids.filter(id=>id!==6),ids);
        if(test.mode==='disabled')assert.ok(r.policy.includes('small-section-queries=false'));
        if(test.mode==='guard')assert.ok(!r.policy?.some(row=>/^(trusted-mods|reviewed-mods[.][a-z]+)=.+$/.test(row)));
        assert.equal(r.runs.length,2);
        for(const row of r.runs){
            assert.equal(row.points,8);
            assert.deepEqual(row.results,expected);
            assert.deepEqual(row.proof.map(p=>p[0]),test.mode==='baseline'?[]:states);
            for(const [mode,queries] of row.proof){
                assert.ok(Number.isSafeInteger(queries));
                if(mode==='auto')assert.ok(queries>=4);
                else assert.equal(queries,0);
            }
        }
        break;
    }
    case 'goals': {
        assert.equal(r.runs.length,1);
        assert.equal(first.players,4);
        const modes=test.mode==='auto'?['auto','safe','off','auto']:[test.mode,test.mode];
        assert.deepEqual(first.choices,modes.flatMap((_,i)=>['wheat','combat'].map(k=>[i,k,i%2?'RFDistant':'RFNear'])));
        assert.deepEqual(first.proof.map(p=>p.option),test.mode==='baseline'?[]:modes);
        if(test.mode==='guard')assert.ok(!r.policy?.some(row=>/^(trusted-mods|reviewed-mods[.][a-z]+)=.+$/.test(row)));
        for(const {option,searches,excluded} of first.proof){
            assert.ok(Number.isSafeInteger(searches)&&Number.isSafeInteger(excluded));
            if(option==='auto')assert.ok(searches>0&&excluded>=2);
            else assert.deepEqual([searches,excluded],[0,0]);
        }
        break;
    }
    case 'entities': {
        if(test.mode==='disabled'){
            assert.ok(r.policy.includes('entity-clocks=false'));
            assert.deepEqual(r.runs,[{independentOff:true,stopped:2}]);
            break;
        }
        assert.equal(r.runs.length,2);
        if(test.mode==='guard')assert.ok(!r.policy?.some(row=>/^(trusted-mods|reviewed-mods[.][a-z]+)=.+$/.test(row)));
        else assert.ok(r.policy.includes('trusted-mods=regionforgeprobe'));
        assert.equal(first.heldMoves,3);assert.equal(first.heldCommits,3);assert.ok(first.staleReturns>=1);
        assert.deepEqual([first.rejected,first.retired,first.errors],[1,516,3]);
        assert.deepEqual(first.outcomes,{timerchain:'COMMITTED',far:'COMMITTED',nested:'COMMITTED',stall:'COMMITTED',
            retired:'UNLOADED',obsolete:'STALE',cancelled:'CANCELLED',rebound:'COMMITTED',oldworld:'STALE',
            newworld:'COMMITTED',badstep:'THREW',badcommit:'THREW',badclass:'THREW',switch:'STOPPED',whileoff:'STOPPED',
            unload:'STALE',recovery:'COMMITTED'});
        const byId=(a,b)=>a[0].localeCompare(b[0]);
        assert.deepEqual(first.commits.slice().sort(byId),[['timerchain',4,24,24],['far',8,24,24],['nested',3,24,24],
          ['stall',18,-24,24],['rebound',6,-24,24],['newworld',7,24,24],['recovery',4,-24,24]].sort(byId));
        assert.deepEqual(next,{reopened:true,replayed:0});
        break;
    }
    case 'residents':
        if (test.mode==='guard') {
            assert.equal(r.runs.length,1);
            assert.deepEqual(first,{guarded:true,delegated:2,commits:[['simsafe',14],['simrecovery',12]],controlledErrors:1,callbackErrors:2,
                residentsOff:0,worldSteps:0});
            assert.ok(!r.policy?.some(row=>/^(trusted-mods|reviewed-mods[.][a-z]+)=.+$/.test(row)));
            break;
        }
        assert.deepEqual(first.computations,[['simfar',12],['simfollow',8],['simcross',32],['simrestored',6]]);
        assert.equal(r.runs.length,2);
        assert.equal(first.slowDelta,0);
        assert.ok(first.fastDelta>=12 && first.moves>=3 && first.invalid>0 && first.retired>=2);
        assert.equal(first.confirmedSwaps,6);
        assert.equal(first.simulated,4);assert.equal(first.simulationSteps,58);
        assert.equal(first.callbackErrors,1);
        assert.equal(first.savedWhileBlocked,true);
        assert.equal(first.before[0],first.after[0]);
        assert.ok(first.after[1]>=first.before[1]+9);
        assert.deepEqual(first.packets,[4,4,2]);
        assert.ok(next.reopened.length===2 && next.reopened.every((v,i)=>v>=first.saved[i] && v<600));
        assert.ok(next.exactlyTwoItems && next.errors===0 && next.steps>0 && first.steps>0);
        break;
    case 'compatibility': {
        assert.equal(r.runs.length,2);
        const utility=test.mode==='utility', scoped=test.mode==='scoped';
        const expected=utility?'utility':test.mode==='utility-extra'?'mismatch':'strict';
        assert.equal(first.profile,expected);
        assert.equal(first.furnace,utility);
        assert.equal(first.campfire,utility||scoped);
        assert.equal(first.cookSteps>0,utility);
        assert.equal(first.campfireSteps>0,utility||scoped);
        assert.equal(first.liveTicks+first.joined,0);
        assert.deepEqual(Object.keys(first.checks).sort(),['campfires','dimensions','entities','furnaces','hoppers','machines','random','scheduled']);
        for (const [feature,blockers] of Object.entries(first.checks)) {
            assert.equal(blockers==='clear',(feature==='campfires' && first.campfire) || (feature==='furnaces' && first.furnace));
            if(expected==='mismatch')assert.deepEqual(blockers.split(',').sort(),
                ['clumps','ferritecore','jade','mixinextras','modernfix']);
        }
        assert.ok(r.policy.includes('trusted-mods='));
        if(!scoped) {
            assert.equal(r.mods.length,test.mode==='utility-extra'?5:4);
            assert.equal(r.sha256['Clumps-forge-1.20.1-12.0.0.4.jar'],'8af01712c0dc32cebaff31795ca6d223fddff2ea9b1f5efbd9c3a586a0dacbc0');
            assert.equal(r.sha256['ferritecore-6.0.1-forge.jar'],'9c2c9396a49e796d88497758caa4637d2bcbb433c318e2dd9cebcffbaf0f6c54');
            assert.equal(r.sha256['modernfix-forge-5.29.0+mc1.20.1.jar'],'df4e60251b15156d095e54a053aac5570efca32ab56db986c7b6702c7ea30120');
        } else assert.ok(r.policy.includes('reviewed-mods.campfires=regionforgeprobe'));
        assert.ok(next.oven>=first.oven && next.fire>=first.fire && next.ironIngot && next.cookedBeef);
        break;
    }
    case 'verify':
        assert.ok(first.stopped&&next.stopped&&next.persisted);
        assert.ok(first.sand===784&&first.water===784&&first.endPortal&&first.machineOutputs===256);
        assert.equal(next.machineOutputs,256);
        for(const run of r.runs){
            const s=run.stats;
            if(test.mode!=='baseline'){
                const extended=r.mods.length>1;
                assert.deepEqual(run.boot,{plan:extended?'MODDED':'STANDARD',skipped:extended?22:0,
                    page:!extended,tracking:!extended});
            }
            assert.equal(s.errors+s.decodeErrors+s.clockErrors,0);
            assert.equal(s.modErrors,test.mode==='api'?3:0);
            if(test.mode==='api')assert.equal(s.modCommitted,15);
            if(test.mode.startsWith('create'))assert.ok(run.modChecks.includes('create_motor_shaft_and_reversed_gear'));
            if(['mods','create','trusted','create-trusted'].includes(test.mode))assert.ok(run.modChecks.includes('cooked_rice'));
        }
        if(test.audit)assert.equal(next.remoteInventories+next.remoteEntities,128);
        if(['auto','trusted','create-trusted'].includes(name)){
            assert.equal(first.stats.liveGuard,'open');
            assert.ok(first.stats.worldPeak>=2&&first.stats.callbackPeak>=2&&first.stats.cookSteps>100);
        }else {
            assert.notEqual(first.stats.liveGuard,'open');
            assert.equal(first.stats.callbackBatches+first.stats.hopperTransfers,0);
        }
        break;
    case 'live':
        if(name==='flight'){
            assert.equal(r.mods.length,1);
            assert.ok(r.flight.qualified>=2&&r.flight.livingSamples>=10);
            assert.equal(r.flight.workers.filter(w=>w.livingTicks>0&&w.positiveCpuSamples>0).length,r.flight.qualified);
            assert.equal(new Set(r.flight.workers.map(w=>w.thread)).size,r.flight.workers.length);
            assert.equal(r.flight.workers.reduce((s,w)=>s+w.livingTicks,0),r.flight.livingSamples);
        }
        if(name==='heavy-live')assert.ok(first.first.entityPeak>=2&&first.first.animalTicks>0&&r.mods.length===9);
        for (const run of r.runs) {
            assert.ok(run.first.census&&run.last.census);
            if(['guard','probe'].includes(test.mode)){
                const p=run.first;
                assert.equal(p.duplicates+p.localCollisions+p.gaps+p.wrongOwner,0);
                assert.equal(p.events,p.animals*p.elapsed);
                verifyDrops(p,run===first,probes);
                assert.equal(p.unique,run.expected);
                assert.ok(probes?p.overlap>=2:p.overlap===1);
            }
        }
        if(first.times.length)assert.ok(first.times.every(x=>x.ms>0&&x.elapsed>=105));
        break;
    case 'crossover': {
        const n=Number(test.args[2]);
        if(name.startsWith('dispatch-')){
            const configured=test.mode!=='disabled',active=test.mode==='auto';
            assert.equal(r.runs.length,2);
            assert.equal(first.workers,n);
            assert.ok([2,4].includes(n));
            assert.ok(first.animals===512&&r.anvil.unique===512&&next.restarted&&next.census);
            assert.equal(r.mods.length,test.mode==='guard'?2:1);
            for(const expected of ['adaptive-entity-batches='+configured,'workers='+n,'entity-ticks=true',
                'parallel-dimensions=off','independent-tasks=false','block-page-cache=false','owner-batching=true',
                'spawn-player-filter=false','local-mob-cap-scan=false','reuse-spawn-tables=false','walk-neighbour-filter=false','empty-fluid-finish=false','supporting-block-search=false','chunk-watch-delta=false','movement-block-search=false','dry-section-filter=false','section-palette-counts=false','skip-stored-heightmaps=false','prepare-section-counts=false'])
                assert.ok(r.policy.includes(expected));
            assert.deepEqual(first.phases.map(p=>p.policy),active?['auto','safe','off','auto']:['auto']);
            for(const p of first.phases){
                assert.equal(p.matched,512);
                for(const key of ['serialSamples','parallelSamples','serialChoices','parallelChoices',
                        'serialRuns','parallelRuns','elapsed','entityBatches','animalTicks','entityGroups'])
                    assert.ok(Number.isSafeInteger(p[key])&&p[key]>=0,key);
                assert.ok(p.elapsed>=(p.policy==='auto'?84:21)&&p.elapsed<300);
                if(active&&p.policy==='auto'){
                    assert.equal(p.parallelSamples,16);
                    assert.equal(p.serialSamples,16);
                    assert.equal(p.parallelChoices+p.serialChoices,1);
                    assert.equal(p.serialRuns,p.serialChoices*(p.elapsed-32));
                    assert.equal(p.parallelRuns,p.parallelChoices*(p.elapsed-32));
                    assert.equal(p.entityBatches,p.parallelSamples+p.parallelRuns);
                }else{
                    assert.equal(p.serialSamples+p.parallelSamples+p.serialChoices+p.parallelChoices+p.serialRuns+p.parallelRuns,0);
                    assert.equal(p.entityBatches,test.mode==='disabled'?p.elapsed:0);
                }
                assert.equal(p.animalTicks,p.entityBatches*512);
                assert.equal(p.entityGroups,p.entityBatches*4);
            }
            break;
        }
        const batched=!name.startsWith('immediate-');
        assert.equal(first.batched,batched);
        assert.ok(r.policy.includes('owner-batching='+batched));
        assert.equal(r.mods.length,1);
        assert.equal(first.workers,n);
        assert.ok(first.animals===512&&r.anvil.unique===512&&next.restarted&&next.census);
        assert.equal(first.warmup.length,2);
        assert.equal(first.samples.length,8);
        assert.equal(first.samples.map(s=>Number(s.enabled)).join(''),n===2?'01101001':'10010110');
        for(const s of [...first.warmup,...first.samples]){
            assert.ok(s.elapsed>=112&&s.ms>0&&s.census===512&&s.p99>=s.p95&&s.p95>=s.p50&&s.p50>0);
            assert.equal(s.ticks,s.enabled?s.elapsed*512:0);
            assert.equal(s.groups,s.enabled?s.elapsed*4:0);
            assert.ok([s.rounds,s.ownerCalls,s.ownerPeak].every(v=>Number.isSafeInteger(v)&&v>=0));
            assert.ok(s.ownerPeak<=n && s.rounds<=s.ownerCalls && s.rounds*s.ownerPeak>=s.ownerCalls);
            if(s.enabled){assert.equal(s.peak,n);assert.ok(s.rounds>0);}
            else assert.equal(s.rounds+s.ownerCalls,0);
        }
        for(const option of ['parallel-dimensions=off','independent-tasks=false','scheduled-ticks=false','machine-ticks=false',
            'parallel-chunk-reads=false','parallel-random-ticks=false','parallel-scheduled-callbacks=false',
            'fast-tracking=false','tracking-window=false','entity-data-index=false','goal-player-filter=false',
            'small-section-queries=false','center-first-transfers=false','fast-packet-compression=false','block-page-cache=false',
            'spawn-player-filter=false','local-mob-cap-scan=false','reuse-spawn-tables=false','walk-neighbour-filter=false','empty-fluid-finish=false','supporting-block-search=false','chunk-watch-delta=false','movement-block-search=false','dry-section-filter=false','section-palette-counts=false','skip-stored-heightmaps=false','prepare-section-counts=false'])assert.ok(r.policy.includes(option));
        break;
    }
    case 'isolation':
        assert.ok(first.held.elapsed>=40&&first.held.local===16&&first.held.remote===24&&first.held.steps===8);
        assert.equal(first.after.clockErrors,3); // one runtime, one assertion, one linkage error
        assert.equal(first.after.modErrors,3);
        assert.equal(first.after.modCommitted,1);
        assert.equal(first.after.modPending,0);
        for (const key of ['clockCapture','clockCommit','mailCapture','mailCompute','mailCommit'])
            assert.ok(first.after.proof.includes(key+'=ISOLATED'),key);
        assert.match(first.after.proof,/mailNext=COMMITTED/);
        assert.ok(first.held.stableTicks>=2);
        assert.equal(first.held.clockParked,1);
        for(const key of ['clockYielding','clockYieldWindows','clockYieldExpired'])assert.equal(first.held[key],0,key);
        assert.equal(first.stopped.clockYielding,0);
        assert.equal(first.held.clockTurns,0);
        assert.equal(first.after.clockParked+first.after.clockTurns,0);
        assert.equal(first.stopped.clockParked+first.stopped.clockTurns,0);
        assert.ok(first.after.clockHandoffs>first.held.clockHandoffs);
        assert.equal(first.after.clockHandoffs-first.held.clockHandoffs,
            first.held.clockParked+first.after.clockConflicts-first.held.clockConflicts);
        assert.match(first.after.proof,/moved=STALE/);
        assert.ok(first.after.mergeMoved>0&&next.persisted.apples===64);
        break;
    case 'topology':
        assert.equal(r.runs.length,2);
        assert.equal(r.anvil.unique,33);
        for(const run of r.runs){
            const c=run.continuous;
            assert.deepEqual(run.phases.map(p=>p.overlap),[2,1,2]);
            assert.deepEqual(run.phases.map(p=>p.middle),[false,true,false]);
            for(const p of run.phases){
                assert.equal(p.events,p.elapsed*33);
                assert.equal(p.workerTicks,p.middle?0:p.events);
                assert.equal(p.groups,p.middle?0:2*p.elapsed);
            }
            assert.ok(c.sectionMoves>=run.switches&&c.unique===33&&c.events===c.elapsed*33);
            assert.equal(c.duplicates+c.gaps+c.localCollisions+c.wrongOwner,0);
        }
        assert.equal(first.switches+next.switches,32);
        break;
    case 'furnaces':
        assert.ok(first.held.slow.progress===1&&first.held.fast.progress>10);
        assert.ok(next.finished.stats.cookSteps>100&&r.runs[2].final.empty.ids.length===0);
        break;
    case 'physics': {
        assert.equal(r.runs.length,2);
        for (const run of r.runs) {
            assert.ok(run.material===784&&run.water===2352&&run.sources===784&&run.xp===192);
            assert.deepEqual(run.savedGravity,{material:784,gaps:16,bases:16});
        }
        assert.ok(probes?first.sourcePeak>=2:first.sourcePeak===1);
        assert.equal(first.spawned,784);
        assert.equal(first.wrongOwner,0);
        for(const key of ['fallingTicks','blockCallbacks'])
            assert.ok(Number.isSafeInteger(first[key]) && (probes?first[key]>=784:first[key]===0));
        const {starts,supports}=first.landing;
        for(const n of [starts,supports])assert.ok(Number.isSafeInteger(n) && n>=16);
        assert.deepEqual(first.landing,{starts,supports,contexts:16,replacements:16,sites:16,pairErrors:0,wrongOwner:0});
        assert.equal(next.landing,undefined);
        break;
    }
    case 'plants':
        for(const run of r.runs)assert.ok(run.mature===764&&run.blocked===4&&run.bad===0&&run.soil===768);
        assert.equal(first.post,4584);
        assert.ok(probes?first.overlap>=2:first.overlap===1);
        break;
    case 'hoppers': {
        assert.equal(first.moved.stages,8);
        assert.ok(first.locked.locked===144&&first.locked.source===144&&next.final.output===1296);
        // Preserve the original checks only for the published 0.5.9 pair.
        if(meta.modSha256==='fce206a320e6097af6b27b82a2125253473972bd30f24166c54fd66c95981563'
                &&meta.probeSha256==='16cb71d97c2b36af172ffcafc8c67bb8e7e8716105d1345b6d314ae7f11b60e6') {
            assert.ok(probes?first.final.hopperTransfers===1584&&first.moved.overlap>=2:first.final.hopperTransfers===0);
            break;
        }
        assert.equal(r.runs.length,2);
        for(const step of [first.moved,first.locked,first.final,next.final]) {
            for(const field of ['errors','invalid','hopperTicks','hopperTransfers','joinedMachineTicks'])
                assert.equal(step[field],0,field);
            assert.equal(step.comparators,24);
        }
        for(const step of [first.moved,first.final]) {
            assert.equal(step.overlap,1);
            assert.match(step.proof,/threads=\[Server thread\]/);
        }
        for(const step of [first.final,next.final])
            assert.deepEqual([step.source,step.moving,step.output,step.locked],[0,0,1296,0]);
        const {head,features,operations}=first.activity;
        assert.equal(head.recording,false);
        assert.equal(head.dropped,0);
        assert.equal(head.entries,operations.length);
        assert.equal(features.length,8);
        assert.ok(features.every(row=>row.unexpected===0&&row.failures===0));
        const moves=operations.filter(row=>row.feature==='hoppers'&&row.operation==='move');
        assert.equal(moves.length,1);
        assert.deepEqual([moves[0].route,moves[0].reason,moves[0].subject,moves[0].count],
            ['OWNER','forge-inventory-owner','minecraft:hopper',1584]);
        break;
    }
    case 'circuits':
        assert.equal(first.waves.length,4);
        assert.ok(first.waves.every(w=>w.frames===30&&w.wrong+w.bad+w.missing===0));
        assert.equal(next.last.gates+next.last.dust+next.last.lamps,756);
        assert.ok(probes?first.last.circuitCallbacks>=1764&&first.last.overlap>=2:first.last.circuitCallbacks===0);
        break;
    case 'village':
        checkRetry(r,probes);
        assert.equal(first.graph.graphErrors,0);
        assert.equal(first.graph.graphRounds,24);
        if(probes)assert.ok(first.graph.leaseChunkHits>0&&first.graph.leaseChunkMisses>0);
        else assert.equal(first.graph.leaseChunkHits+first.graph.leaseChunkMisses,0);
        if(probes)assert.ok(first.graph.graphWorkers>=20&&first.graph.poiSettledReads>0&&first.graph.poiPendingReads>0);
        else assert.equal(first.graph.graphWorkers+first.graph.poiSettledReads+first.graph.poiPendingReads,0);
        assert.equal(first.released.jobs,0);
        assert.ok(probes?first.idle.idleWorkers>0:first.idle.idleWorkers===0);
        assert.ok(r.runs.every(r=>r.final.farmers===4&&r.final.sites===4&&r.final.invalid+r.final.wrongOwner===0));
        break;
    case 'launch':
        assert.ok(r.passed&&r.onlineMode&&r.sessions.length===2&&r.sessions.every(s=>s.stopped));
        assert.equal(r.bypass,name==='bypass');
        assert.deepEqual(r.sessions.map(x=>x.restart),[false,true]);
        for(const s of r.sessions){
            assert.equal(s.observedSeed,'1406192349619299901');
            assert.ok(s.netherPortal&&s.barrel&&s.startMs>0);
            if(r.bypass)assert.equal(s.worldPeak+s.worldBatches+s.portals,0);
            else {
                assert.ok(s.worldPeak>=2&&s.worldBatches>1);
                if(!s.restart)assert.ok(s.portals>=1);
            }
        }
        break;
    case 'players':
        assert.ok(r.stopped&&r.reload&&r.save&&r.errors===0&&r.vanillaClients.length===3);
        assert.ok(r.census.every(c=>c.perDimension.every(n=>n===r.aiMobs/3)));
        assert.ok(r.tickSamples.length>=5&&r.tickSamples.every(s=>s.elapsed>=105&&s.ms>0));
        if(test.mode==='auto'&&r.regional)assert.ok(r.entityPeak>=2&&r.villagerTicks>0);
        break;
    case 'benchmark':
        assert.ok(r.passed&&r.phases.length===3&&r.phases.every(p=>p.samples.every(s=>s.elapsed>=105&&s.ms>0)));
        if(r.mode==='auto')assert.ok(r.phases.at(-1).samples.at(-1).cookSteps>0);
        break;
    default: throw Error('Unknown case '+name);
    }
}

function checkRetry(r,parallel) {
    const {idle,graph}=r.runs[0];
    assert.equal(idle.retryWorkers,idle.idleWorkers);
    if(parallel)assert.ok(idle.retryWorkers>=50&&idle.poiRetryDraws>=idle.retryWorkers);
    else assert.equal(idle.retryWorkers+idle.poiRetryDraws,0);
    assert.ok(graph.retrySerial>=idle.retrySerial+32);
    for(const {final} of r.runs){
        assert.equal(final.retryUnsafe,0);
        assert.ok(final.retrySerial>=32);
        assert.equal(final.retryOwnerDraws,final.retrySerial+4);
    }
}
// The development checkpoint is an explicit subset, never an input to
// --collect, the published index, or a release verification.
if(action==='--check-snapshot'){
    assert.equal(process.argv.length,3,'No alternate folder or profile for the archived snapshot');
    const snapshot=json('docs/results/v0.5.9-o.json');
    assert.deepEqual(Object.keys(snapshot).sort(),['binaries','data','profile']);
    assert.equal(snapshot.profile,'r59o');
    const binaries={
        modSha256:'e1e076f8fc9cf55c9d229307d57594aab89bf37321360195a2da07bea356a234',
        probeSha256:'72a17094589a0b36dd778180a7a011e267743013eb381e140b4480fc9d6559a3',
        setupSha256:'6101115f3516b76eca962826cad2faca39b852ebefd1f8ecb6aa99aea5fabc52'
    };
    assert.deepEqual(snapshot.binaries,binaries);
    const selected=cases(snapshot.profile).filter(t=>
        ['packing','arrivals','tick-index','autosave'].includes(t.script)||
        ['pages','pages-pressure','pages-off','auto','mods','create','utility','additional','strict-three','feature-only'].includes(t.id));
    assert.equal(selected.length,25);
    assert.deepEqual(Object.keys(snapshot.data).sort(),selected.map(t=>t.id).sort());
    for(const plan of selected){
        const record=snapshot.data[plan.id];
        assert.equal(record.world,plan.world);
        assert.equal(record.profile,snapshot.profile+'-'+plan.id);
        validate(plan,record,binaries);
    }
    console.log('PASS',selected.length,'targeted development cases for build O. Full release suite not implied.');
    process.exit(0);
}
const data={};
function compareHeights() {
    const ids=['palette','palette-base','palette-guard','palette-off','heightmaps-off','prepared-off','prepared-direct'];
    const proofs=ids.filter(id=>data[id]).map(id=>data[id].runs[1].heightDigest);
    if(proofs.length>1)assert.equal(new Set(proofs).size,1,'Saved heightmaps differ across configurations');
}
let meta;
if(action==='--collect'||action==='--partial'){
    const revisions=Object.fromEntries(override.map(x=>x.split('=')));
    const planned=cases(prefix);
    for(const k of Object.keys(revisions))assert.ok(planned.some(t=>t.id===k),k);
    meta={version:'0.5.9',game:'1.20.1',forge:'47.4.32',java:17,modSha256:hash(path.join('build',mod)),
        probeSha256:hash('build/regionforgeprobe.jar'),setupSha256:hash('build/regionforge-setup.jar'),cases:[]};
    for(const ref of planned){
        const version=revisions[ref.id]??prefix;
        const plan=cases(version).find(t=>t.id===ref.id);
        const marker=path.join(work,'suite-'+version,plan.id+'.pass.json');
        if(action==='--partial'&&!fs.existsSync(marker))continue;
        const pass=json(marker);
        assert.deepEqual(pass.test,plan);
        assert.equal(pass.digest,meta.modSha256);
        assert.equal(pass.probe,meta.probeSha256);
        const dir=path.join(work,plan.fixture,'test-results');
        const file=path.join(dir,plan.file+'.json');
        assert.equal(pass.summary,hash(file));
        const value=json(file);
        const test=plan.script==='benchmark'?{...plan,audit:'machines'}:plan;
        if(test.audit==='machines'&&(action==='--collect'||!fs.existsSync(path.join(dir,test.world+'-anvil.json')))){
            const audit=spawnSync(process.execPath,['test/integration/audit.mjs',path.join(work,test.fixture),test.world,'machines'],
                {encoding:'utf8',windowsHide:true});
            assert.equal(audit.status,0,audit.stderr||String(audit.error));
        }
        if(test.audit)value.anvil=json(path.join(dir,test.world+'-anvil.json'));
        validate(test,value,meta);
        data[plan.id]=value;
        const indexed={...test,sha256:digest(encode(value))};
        verifyPlan(indexed);
        meta.cases.push(indexed);
    }
    compareHeights();
    if(action==='--partial'){
        console.log('PASS verified',meta.cases.length,'of',planned.length,'completed summaries. Nothing published.');
        process.exit(0);
    }
    fs.mkdirSync(output,{recursive:true});
    for(const [id,value] of Object.entries(data))fs.writeFileSync(path.join(output,id+'.json'),encode(value));
    fs.writeFileSync(indexFile,encode(meta));
}else{
    meta=json(indexFile);
    assert.equal(meta.version,'0.5.9');
    assert.deepEqual(meta.cases.map(t=>t.id),cases().map(t=>t.id));
    for(const test of meta.cases){
        verifyPlan(test);
        const file=path.join(output,test.id+'.json');
        assert.equal(hash(file),test.sha256);
        data[test.id]=json(file);
        validate(test,data[test.id],meta);
    }
    compareHeights();
}
// The packet-level checks are independent of the performance matrix.
const visibility=[
    ['extended','102,103,104'],['near','101,102,103,104'],['far','102,103,104'],
    ['outside view',''],['re-enter view','102,103,104'],['passenger removed','104'],
    ['approach','101,102,103,104'],['remount','102,103,104'],
    ['entity moved away','102,103,104'],['entity returned','101,102,103,104'],['old pairs removed',''],
    ['new tracker','105'],['replacement tracker','101,102,103,104'],['outside range again','102,103,104']
];
const transitions=['safe','off','auto'].flatMap(mode=>[
    [mode+' near','101,102,103,104'],[mode+' far','102,103,104']]);
for(const mode of ['baseline','auto','disabled','guard']){
    const r=json(path.join(output,'tracking',mode+'.json'));
    assert.equal(r.mode,mode);
    assert.equal(r.passed,true);
    const changes=[['initial',7.5,true],['updated',6.5,false]];
    if(mode==='auto')for(const s of ['safe','off','auto'])changes.push([s+' on',4.5,true],[s+' off',2.5,false]);
    assert.deepEqual(r.changes,changes.map(([label,health,glowing])=>({label,health,glowing})));
    if(mode!=='baseline'){
        assert.equal(r.initial.dataIndex,mode==='auto');
        assert.equal(r.final.dataIndex,mode==='auto');
        if(mode==='auto')assert.ok(r.final.entries>r.initial.entries);
        else assert.equal(r.final.entries+r.initial.entries,0);
    }
    assert.deepEqual(r.observations,mode==='auto'?[...visibility,...transitions]:visibility);
    assert.equal(Object.keys(r.sha256).length,({baseline:0,auto:1,disabled:1,guard:4})[mode]);
    if(mode==='baseline')continue;
    assert.equal(r.sha256[mod],meta.modSha256);
    if(mode==='guard'){
        for(const jar of ['Clumps-forge-1.20.1-12.0.0.4.jar','modernfix-forge-5.29.0+mc1.20.1.jar','ferritecore-6.0.1-forge.jar']){
            assert.match(r.sha256[jar],/^[a-f0-9]{64}$/);
            assert.equal(r.sha256[jar],data.mods.sha256[jar]);
        }
    }
    verifyHealth(r.initial.health);
    verifyHealth(r.final.health,100);
    assert.ok(r.final.health[1].samples>=r.initial.health[1].samples);
    assert.equal(r.initial.active,mode==='auto');
    assert.equal(r.final.active,mode==='auto');
    for(const counter of ['empty','mounted','builds','visits','skips']){
        if(mode==='auto')assert.ok(r.final[counter]>r.initial[counter]);
        else assert.equal(r.final[counter],0);
    }
}
console.log('PASS 4 entity tracking scenarios, 62 visibility checks, 14 live health and glow changes');
const legacyReads=json(path.join(output,'reads-disabled.json'));
assert.equal(legacyReads.sha256[mod],meta.modSha256);
assert.equal(legacyReads.sha256['regionforgeprobe.jar'],meta.probeSha256);
assert.ok(legacyReads.policy.includes('settled-poi-reads=false')&&legacyReads.policy.includes('lease-chunk-cache=false'));
checkRetry(legacyReads,true);
const graph=legacyReads.runs[0].graph;
assert.ok(graph.graphRounds===24&&graph.graphWorkers>=20&&graph.graphErrors===0);
assert.equal(graph.poiSettledReads+graph.poiPendingReads+graph.leaseChunkHits+graph.leaseChunkMisses,0);
assert.ok(legacyReads.runs.length===2&&legacyReads.runs.every(x=>x.final.sites===4&&x.final.farmers===4&&x.final.invalid+x.final.wrongOwner===0));
console.log('PASS original owner path with two optimizations disabled');
const model=reportModel(meta,data);
const template=fs.readFileSync('tools/bench-report.html','utf8').replaceAll('\r\n','\n');
assert.equal(template.split('/*DATA*/').length,2);
const rendered=template.replace('/*DATA*/',()=>JSON.stringify(model).replaceAll('<','\\u003c'));
const validation='docs/VALIDATION.md';
const source=fs.readFileSync(validation,'utf8').replaceAll('\r\n','\n');
const from='<!-- MEASUREMENTS_BEGIN -->',to='<!-- MEASUREMENTS_END -->';
assert.ok(source.split(from).length===2&&source.split(to).length===2&&source.indexOf(from)<source.indexOf(to));
const markdown=source.slice(0,source.indexOf(from)+from.length)+'\n\n'+validationData(model,data,legacyReads)+'\n\n'+source.slice(source.indexOf(to));
if(action==='--check'){
    assert.equal(digest(fs.readFileSync(report,'utf8').replaceAll('\r\n','\n')),digest(rendered));
    assert.equal(digest(source),digest(markdown),'VALIDATION.md differs from the verified measurements');
}else{
    fs.writeFileSync(report,rendered);
    fs.writeFileSync(validation,markdown);
}
console.log('PASS',meta.cases.length,'verified cases,',model.scenarios.length,'matched comparisons, SHA-256',meta.modSha256);

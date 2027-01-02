// node test/integration/strict-crowd-proof.mjs <stopped fixture> <label> normal4|normal6
import assert from 'node:assert/strict';
import {createHash} from 'node:crypto';
import fs from 'node:fs';
import {createRequire} from 'node:module';
import path from 'node:path';
import {gunzipSync} from 'node:zlib';
import {inspectCrowdSave} from './crowd-audit.mjs';
import {checkStrictSample,readStrictGates,strictArguments,strictPack} from './crowd-guards.mjs';
import {expectedMods} from './forge-matrix.mjs';
import {inspectRegions} from './region-audit.mjs';
import {storageControls,verifyStorage} from './storage-proof.mjs';
import {parseTravelHealth,verifyHealth} from './tick-health.mjs';

const [directory,label,mode,route,count,windows,layout,kind]=strictArguments(process.argv.slice(2));
const root=fs.realpathSync(directory),world='rf-crowd-'+label,pack=strictPack(root);
const digest=bytes=>createHash('sha256').update(bytes).digest('hex');
function read(...parts){
    const file=path.join(root,...parts),stat=fs.lstatSync(file);
    assert.ok(stat.isFile()&&stat.nlink===1&&fs.realpathSync(file)===file);
    return fs.readFileSync(file);
}
const raw=read('test-results',world+'.json'),receipt=digest(raw),report=JSON.parse(raw);
const rawProof=read('test-results',world+'.region-proof'),proof=JSON.parse(rawProof);
const log=read('test-results',world+'.log').toString('utf8');
assert.match(log,/All dimensions are saved/);
assert.match(log,/Saved the game/);
assert.doesNotMatch(log,/A single server tick took|\/(?:ERROR|FATAL)\]|^Exception in thread|^Caused by:/m);
const lines=log.split(/\r?\n/).filter(s=>s.includes('{"type":"compat'));
const before=readStrictGates(lines.slice(0,lines.length/2).join('\n'));
const after=readStrictGates(lines.slice(lines.length/2).join('\n'));
assert.deepEqual(after,before);

// Forge records the actual loaded IDs in the world, including the embedded MixinExtras.
const nbt=createRequire(import.meta.url)('prismarine-nbt');
const level=read(world,'level.dat');
const {Data,fml}=nbt.simplify(nbt.parseUncompressed(gunzipSync(level,{maxOutputLength:16*1024*1024}),'big'));
assert.equal(Data.LevelName,world);
assert.equal(Data.WorldGenSettings.dimensions['minecraft:overworld'].generator.type,'minecraft:noise');
const mods=Object.fromEntries(fml.LoadingModList.map(m=>[m.ModId,m.ModVersion]));
assert.equal(fml.LoadingModList.length,Object.keys(mods).length);
assert.deepEqual(mods,{minecraft:'1.20.1',forge:'47.4.32',regionforge:'0.5.9',mixinextras:'0.4.1',
    ...Object.fromEntries(expectedMods('v2-strict').map(m=>[m.slug.replaceAll('-',''),m.version]))});

// Bind the requested label before opening any save selected by the receipt.
assert.equal(report.label,label);
const audit=inspectCrowdSave(root,report),scan=inspectRegions(root,world);
const stages=['boot','login','spread','farm'];
const walks=Array.from({length:Number(windows)},(_,i)=>'span-'+(i+1));
const tags=['start','ready','platforms','arrived','settled','released','steady',...walks];
const positive=n=>assert.ok(Number.isSafeInteger(n)&&n>0);
// Each capture is delimited by the runner's console barrier. Reparse the
// independent log so changing a span in both copies in the receipt still fails.
let cursor;
const captures=log.split(/\[Server\] SOIL_SYNC_\d+_END\b/)
    .filter(s=>/\bhealth (?:cursor=|window=\d+[^\r\n]+? workOver50=\d+ cursor=)/.test(s))
    .map(s=>{
        const {span,next}=parseTravelHealth(s,cursor);
        cursor=next;
        const game=Number(s.match(/The time is (\d+)/)?.[1]);
        positive(game);
        return {game,span};
    });
assert.equal(captures.length,tags.length);
function verify(r,p){
    const {stats,phases,rows}=r;
    assert.deepEqual([r.label,r.mode,r.serverMode,r.route,r.count,r.windows,r.terrain,r.view,r.floor,stats.layout,stats.travel],
        [label,'strict-three',mode,route,Number(count),Number(windows),'normal',Number(kind.at(-1)),300,layout,route]);
    assert.equal(r.core,pack.sha256[pack.core]);
    assert.deepEqual(r.guarded,{...pack,before,after});
    assert.deepEqual(r.audit,audit);
    assert.deepEqual(p,{label,receipt,watchdog:false,...scan});
    assert.equal(r.loginMs.length,r.count/4);
    [...r.loginMs,stats.keepMin,stats.chunksMin,stats.spreadMs,stats.flushMs,r.stopMs].forEach(positive);
    const {elapsedMs,polls,remaining}=stats.disconnect;
    positive(polls);
    assert.ok(Number.isSafeInteger(elapsedMs)&&elapsedMs>=1699&&elapsedMs<=45000);
    assert.ok(Number.isSafeInteger(remaining)&&remaining>=0&&remaining<=r.count);
    assert.equal(remaining===0,polls===1);
    assert.deepEqual(phases.map(s=>s.stage),stages);
    assert.equal(rows.length,r.windows);
    for(const sample of [...phases,...rows]){
        checkStrictSample(sample);
        assert.equal(sample.players,sample.stage==='boot'?0:r.count);
        verifyHealth(sample.tick,sample.stage==='farm'||sample.stage.startsWith('walk-')?100:1);
    }
    const timeline=stats.timeline;
    assert.deepEqual(timeline.map(t=>t.tag),tags);
    assert.deepEqual(timeline.map(({game,span})=>({game,span})),captures);
    let ticks=0;
    for(let i=1;i<timeline.length;i++){
        const prev=timeline[i-1],entry=timeline[i],span=entry.span;
        assert.equal(entry.game-prev.game,span.samples);
        assert.ok(entry.ms>prev.ms);
        const index=i-(timeline.length-rows.length);
        if(index<0)continue;
        const row=rows[index];
        assert.equal(row.stage,'walk-'+(index+1));
        assert.ok(span.samples>=100);
        assert.ok(Number.isSafeInteger(row.elapsedTicks)&&row.elapsedTicks>=105);
        assert.deepEqual(row.span,span);
        positive(row.cpu.samples);
        assert.ok(Number.isSafeInteger(row.cpu.elapsedMs)&&row.cpu.elapsedMs>=1000);
        for(const k of ['jvmCores','mainCores','regionCores'])assert.ok(Number.isFinite(row.cpu[k])&&row.cpu[k]>=0);
        ticks+=span.samples;
    }
    assert.deepEqual(stats.arrivals,{candidates:0,held:0,limit:16,holdTicks:60,bursts:0,
        accepted:0,released:0,failed:0,releaseErrors:0});
    assert.deepEqual(stats.packing,{uniform:0,mixed:0});
    const {storage}=storageControls(r,receipt,p);
    assert.deepEqual([storage.parallel,storage.lookup,storage.paced],[false,false,false]);
    verifyStorage({storage,receipt,experiment:{terrain:r.terrain},mode:r.serverMode,players:r.count,
        audit,coverage:'continuous',windows:r.windows,summary:{ticks}});
    return ticks;
}

// Reuse the independent disk observations. Corrupt only the in-memory claims,
// so failures exercise the specific checks instead of just a receipt hash mismatch.
const ticks=verify(report,proof);
const controls=[
    r=>r.serverMode='off',r=>r.view=10-r.view,r=>delete r.guarded.sha256[pack.core],
    r=>r.guarded.before.mods.pop(),r=>r.guarded.after.features[0].reviewClear=true,
    r=>r.phases[2].workers++,r=>delete r.rows[17].joinedMachineTicks,r=>r.rows[59].players--,
    r=>r.stats.timeline[3].game++,r=>r.rows[22].span.cursor++,r=>r.stats.writing.writeErrors++,
    r=>r.audit.items--,(_,p)=>p.receipt='stale',(_,p)=>p.digest='stale'
];
for(const change of controls){
    const [r,p]=structuredClone([report,proof]);
    change(r,p);
    assert.throws(()=>verify(r,p),assert.AssertionError);
}
console.log(JSON.stringify({label,mode:report.mode,serverMode:mode,view:report.view,windows:report.windows,ticks,
    receiptSha256:receipt,regionProofSha256:digest(rawProof),levelSha256:digest(level),sha256:pack.sha256,
    mods,blocked:before.features.map(f=>f.feature),audit,regions:scan,rejections:controls.length}));
console.log('PASS',label,report.windows,'windows',ticks,'ticks',controls.length,'rejected records');

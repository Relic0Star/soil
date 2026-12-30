// Synthetic fixtures only. No local server, release JARs or real client reports.
import assert from 'node:assert/strict';
import {createHash} from 'node:crypto';
import {readFileSync} from 'node:fs';
import {receipt} from './common-profiles.mjs';
import {clientsReport,currentInventory,verifyClientsReport} from './concurrent-current.mjs';

const sha=data=>createHash('sha256').update(data).digest('hex');
const names=['regionforge-1.20.1-0.5.9.jar','soil-plugins-1.20.1-0.1.5.jar','soil-runtime-1.20.1-0.1.5.jar',
    'test-soilcheck.jar','soilwhere-mod.jar','soilwhere-plugin.jar','test-bukkit.jar','test-spigot.jar','test-paper.jar','test-interop.jar'];
const build=Object.fromEntries(names.map(name=>[name,sha('synthetic client report '+name)]));
const common={minecraft:'1.20.1',forge:'47.4.32',java:17,regionForge:'0.5.9',pluginBridge:'0.1.5',sha256:build};
const text=JSON.stringify(common)+'\n';
const modes=['forgeperms','luckperms'];
const rows=['steady','walk','farm'].flatMap(kind=>modes.map(mode=>{
    const steady=kind==='steady';
    const samples=Array.from({length:steady?6:12},()=>({tps:20,workP95:6.5,intervalMax:54,intervalOver100:0}));
    samples[1]={tps:19.75,workP95:12.25,intervalMax:101.5,intervalOver100:1};
    samples[2]={tps:20,workP95:10,intervalMax:100,intervalOver100:1};
    samples[3]={tps:20,workP95:10,intervalMax:100,intervalOver100:0};
    return {mode,kind,minTps:19.75,highestWorkP95Ms:12.25,maxIntervalMs:101.5,intervalsOver100Ms:2,slowestBatchMs:18,
        ...(steady?{clients:24,sessions:36,areas:6,windows:6,elapsedTicks:630,sampledTicks:600,commandReplies:852,
            asyncPermissionReplies:192,asyncPermissionDenials:12,positionReplies:240,positionDenials:12}:
            {clients:40,sessions:60,areas:10,windows:12,elapsedTicks:1261,sampledTicks:1200,commandReplies:2380,
                asyncPermissionReplies:560,asyncPermissionDenials:20,positionReplies:640,positionDenials:20,
                stepPackets:19200,blocksPerPlayer:192,confirmedCrossings:480,corrections:0}),
        ...(kind==='farm'?{cows:240,hoppers:40,items:12800,transferred:2000}:{}),samples};
}));
const report=clientsReport([...rows].reverse(),Buffer.from(text));
assert.deepEqual(report.runs,rows);
assert.equal(report.commonSha256,sha(text));
assert.equal(report.coreSha256,build[names[0]]);
assert.equal(report.runnerSha256,sha(readFileSync(new URL('concurrent.mjs',import.meta.url))));
for(const mode of modes)
    assert.equal(report.inventorySha256[mode],receipt(currentInventory(common,mode,build)));
assert.notEqual(report.inventorySha256.forgeperms,report.inventorySha256.luckperms);
assert.deepEqual(verifyClientsReport(JSON.parse(JSON.stringify(report)),text),report);
assert.deepEqual(verifyClientsReport(report,Buffer.from(text)),report);

let rejected=0;
function reject(change,commonText=text) {
    const proof=structuredClone(report);
    change(proof);
    assert.throws(()=>verifyClientsReport(proof,commonText),error=>
        error instanceof assert.AssertionError && !error.message.includes('PRIVATE_FIXTURE'));
    rejected++;
}
reject(p=>p.runs.pop());
reject(p=>p.runs.push(p.runs[0]));
reject(p=>p.runs.reverse());
reject(p=>p.runs[1]=p.runs[0]);
reject(p=>p.runs[2].kind='unknown');
reject(p=>p.runs[0].mode='unknown');
reject(p=>p.runs[5].samples.pop());
reject(p=>p.runs[0].samples.push(p.runs[0].samples[0]));
reject(p=>p.runs[0].samples[1].tps=20);
reject(p=>p.runs[2].samples[1].intervalMax=102);
reject(p=>p.runs[3].samples[1].workP95=13);
reject(p=>p.runs[5].samples[1].intervalOver100=2);
for(const key of ['minecraft','forge','java','regionForge','pluginBridge','commonSha256','coreSha256','runnerSha256'])
    reject(p=>p[key]=sha('stale'));
reject(p=>p.inventorySha256.luckperms=p.inventorySha256.forgeperms);
reject(p=>delete p.inventorySha256.forgeperms);
reject(()=>{},text.trim());
for(const edit of [c=>c.regionForge='0.5.8',c=>c.pluginBridge='0.1.4',c=>c.sha256[names[0]]=sha('old core'),
    c=>c.sha256[names[1]]=sha('old bridge'),c=>c.sha256[names[9]]=sha('old test plugin'),c=>delete c.sha256[names[4]]]) {
    const c=structuredClone(common);
    edit(c);
    const stale=JSON.stringify(c);
    reject(p=>p.commonSha256=sha(stale),stale);
}
for(const object of [p=>p,p=>p.inventorySha256,p=>p.runs[0],p=>p.runs[3].samples[2]])
    reject(p=>object(p).extra='PRIVATE_FIXTURE');
reject(p=>p.runs[0].kind='PRIVATE_FIXTURE');
reject(p=>p.runs[0].stepPackets=0);
reject(p=>p.runs[2].items=0);
for(const key of ['clients','sessions','areas','windows','sampledTicks','commandReplies','asyncPermissionReplies',
    'asyncPermissionDenials','positionReplies','positionDenials','stepPackets','blocksPerPlayer','confirmedCrossings',
    'corrections','cows','hoppers','items','minTps','highestWorkP95Ms','maxIntervalMs','intervalsOver100Ms'])
    reject(p=>p.runs[5][key]++);
for(const [key,value] of [['elapsedTicks',1259],['elapsedTicks',1260.1],['slowestBatchMs',0],['slowestBatchMs',30001],
    ['transferred',39],['transferred',12801],['transferred',41.5]])reject(p=>p.runs[4][key]=value);
// Place invalid values below the maxima or adjust totals, so a summary-only
// check would not necessarily notice malformed or impossible windows.
for(const [key,value] of [['workP95',-1],['workP95',6.501],['workP95','7'],['workP95',NaN],
    ['intervalMax',0],['intervalMax',5],['tps',21],['tps',19.999]])
    reject(p=>p.runs[0].samples[0][key]=value);
for(const count of [1,0.5,-1,101])reject(p=>{
    p.runs[0].samples[0].intervalOver100=count;
    p.runs[0].intervalsOver100Ms+=count;
});
reject(p=>{
    p.runs[1].samples[1].intervalOver100=0;
    p.runs[1].intervalsOver100Ms--;
});
reject(p=>{
    p.runs[2].samples[1].intervalOver100=70;
    p.runs[2].intervalsOver100Ms=71;
});
reject(p=>p.runs[3].samples[1].tps=p.runs[3].minTps=0);
reject(p=>p.runs[3].samples[1].tps=p.runs[3].minTps=5);
reject(p=>p.runs[3].samples[1].workP95=p.runs[3].highestWorkP95Ms=101);
reject(p=>{
    p.runs[3].samples[1].intervalMax=p.runs[3].maxIntervalMs=200;
    p.runs[3].samples[1].tps=p.runs[3].minTps=6;
});
reject(p=>p.runs[0].samples[0].intervalOver100=-0);
console.log('PASS synthetic six-run client report, both backends and '+rejected+' invalid public reports rejected');

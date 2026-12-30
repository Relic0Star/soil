// In-memory release records and a fake process runner only. No JDK or build required.
import assert from 'node:assert/strict';
import {createHash} from 'node:crypto';
import path from 'node:path';
import {cases} from '../test/integration/cases.mjs';
import {verifyServer} from './VerifyServer.mjs';
import {authmePlan,checkedBytes} from '../plugin-bridge/test/server-setup.mjs';

const suite='docs/results/v0.5.9/', index=suite+'index.json', plugins='plugin-bridge/common-results.json';
const core='regionforge-1.20.1-0.5.9.jar', probe='regionforgeprobe.jar';
const mock=new Map();
function artifact(name) {
    const bytes=Buffer.from('simulated '+name);
    mock.set(name,bytes);
    return createHash('sha256').update(bytes).digest('hex');
}
const modSha256=artifact('build/'+core), probeSha256=artifact('build/'+probe);
const setupSha256=artifact('build/regionforge-setup.jar');
const sha256={[core]:modSha256};
for(const name of ['soil-plugins-installer.jar','soil-plugins-1.20.1-0.1.5.jar',
        'soil-runtime-1.20.1-0.1.5.jar','soil-server-setup.jar'])
    sha256[name]=artifact('plugin-bridge/build/'+name);
mock.set(index,{version:'0.5.9',game:'1.20.1',forge:'47.4.32',java:17,modSha256,probeSha256,setupSha256,
    cases:cases().map(({id})=>({id}))});
mock.set(plugins,{regionForge:'0.5.9',minecraft:'1.20.1',forge:'47.4.32',java:17,pluginBridge:'0.1.5',sha256,
    profiles:Array.from({length:12},(_,i)=>({mode:'test-'+i})),crowd:[{mode:'load-1'},{mode:'load-2'}],
    authFailures:{mode:'negative'},regressions:Array.from({length:10},(_,i)=>({fixture:'regression-'+i})),
    exampleBundles:[{mode:'forgeperms'},{mode:'luckperms'}]});
for(const label of ['launch','bypass'])mock.set(suite+label+'.json',{sha256:modSha256,setupSha256});
for(const mode of ['baseline','auto','disabled','guard'])
    mock.set(suite+'tracking/'+mode+'.json',{mode,passed:true,sha256:mode==='baseline'?{}:{[core]:modSha256}});
mock.set(suite+'reads-disabled.json',{mode:'probe',sha256:{[core]:modSha256,[probe]:probeSha256}});

const readRecord=suite+'reads-modified.json';
mock.set(readRecord,['control','supplier','storage'].map((mode,i)=>({
    mode,profile:mode,world:'rf-read-'+mode,mods:[core,'soilreadcompat.jar'],
    policy:['workers=4','compatibility-profile=strict','trusted-mods=','parallel-chunk-reads=true'],
    sha256:{[core]:modSha256,'soilreadcompat.jar':String(i).repeat(64)},
    runs:[1,2].map(n=>({raw:'original',result:i===0?'original':mode,writes:1,hooks:i===0?0:1,
        wrongThread:0,parallelReads:i===0,chunkDecodes:i===0?n:0,decodeErrors:0}))
})));
const dropRecord=suite+'drop-conflict.json';
mock.set(dropRecord,{world:'rf-live-extra',mode:'drop-conflict',passed:true,unique:133,basins:4,custom:1,
    sha256:{[core]:modSha256,[probe]:probeSha256,'soildropcompat.jar':'b'.repeat(64)},
    runs:[83,27].map(elapsed=>({updates:40*elapsed,friction:10*elapsed,wrongOwner:0,elapsed,regionalDropTicks:0,
        frictionDrops:32,frictionCalls:8*elapsed,fluidDrops:4,fluidCalls:4*elapsed,modItemTicks:elapsed,
        modItemWrongOwner:0,fluidWrongOwner:0,frictionWrongOwner:0,expires:4*elapsed,expireWrongOwner:0,
        falls:8*elapsed,extinguishes:8*elapsed,pushes:8*elapsed,propertyWrongOwner:0,
        ignitions:elapsed,fireChecks:2*elapsed,fireWrongOwner:0,contacts:8*elapsed,contactWrongOwner:0,
        speeds:12*elapsed,speedWrongOwner:0,shapes:16*elapsed,shapeWrongOwner:0,typeReads:36*elapsed,typeWrongOwner:0,
        wades:4*elapsed,wetChecks:8*elapsed,animalFriction:4*elapsed,travelWrongOwner:0,
        drownChecks:4*elapsed,drownWrongOwner:0,wetBreaths:4*elapsed,dryBreaths:4*elapsed,breathWrongOwner:0,
        wallChecks:4*elapsed,wallShapes:4*elapsed,wallWrongOwner:0,equips:4,unequips:4,equipmentWrongOwner:0,
        attributeReads:8,attributeEvents:8,
        pathSamples:4,pathRegional:4,pathCases:24,pathCallbacks:48,pathWrongOwner:0,pathMismatches:0,
        swaps:2,restores:2,limits:2,limitWrongOwner:0,mergeHeads:4,mergeReturns:4,mergeWrongOwner:0,
        mountedTicks:2,mountedWrongOwner:0,animals:96,overlap:4,animalTicks:96*elapsed,entityPeak:4}))});
const pack=['--pack','test forge','new output'],check=['--check','new output'];
const verify=['tools/CheckServer.java',path.resolve(check[1])];
const commands=[['tools/Results.mjs','--check'],['plugin-bridge/test/common-report.mjs','--check','--build'],
    ['tools/PluginReport.mjs','--check'],['plugin-bridge/test/mixed-proof.mjs','--check'],
    ['plugin-bridge/test/server-setup.mjs',path.resolve(pack[1])],
    ['tools/Release.java',path.resolve(pack[1]),verify[1],'--server-only'],verify];
function simulate(args,mutate=()=>{},stop=-1) {
    const data=structuredClone(mock),calls=[];
    mutate(data);
    const run=(cmd,argv)=>{
        calls.push(argv);
        if(calls.length-1===stop)throw Error('simulated check failure');
    };
    const read=name=>{
        assert.ok(data.has(name),'Missing '+name);
        const v=data.get(name);
        return v instanceof Uint8Array?Buffer.from(v):Buffer.from(JSON.stringify(v));
    };
    return {calls,start:()=>verifyServer(args,run,read)};
}
for(const [args,expected] of [[pack,commands],[check,[...commands.slice(0,4),verify]]]) {
    const {start,calls}=simulate(args);
    start();
    assert.deepEqual(calls,expected);
}
let rejected=0;
for(const folder of ['test cache','.work/compat-059/r-authme']) {
    const {start,calls}=simulate([...pack,'--authme-source',folder]);
    start();
    const expected=structuredClone(commands);
    expected[4].push(path.resolve(folder));
    assert.deepEqual(calls,expected,'Private input must only reach the setup test');
}
const cached=authmePlan(false),fixture=authmePlan(true);
assert.equal(cached.length,40);
assert.equal(cached[0].name,'AuthMe-5.7.0.jar');
for(const [i,pin] of cached.entries()) {
    assert.equal(pin.relative,pin.name);
    assert.deepEqual(fixture[i],{...pin,relative:(i===0?'plugins/':'soil-libs/authme/')+pin.name});
    assert.throws(()=>checkedBytes(pin,Buffer.from('tampered')),/Checksum mismatch/);
    rejected++;
}
const sample=Buffer.from('test-only');
assert.equal(checkedBytes({name:'example.jar',sha256:createHash('sha256').update(sample).digest('hex')},sample),sample);
for(const args of [[],['--pack','forge'],['--check','out','--server-only'],['--pack','forge',' '],['--partial','out'],
        [...pack,'--authme-source'],[...pack,'--authme-source',' '],[...pack,'--unknown','dir'],
        [...pack,'--authme-source','dir','extra'],[...check,'--authme-source','dir']]) {
    const {start,calls}=simulate(args);
    assert.throws(start,/VerifyServer\.mjs/);
    assert.deepEqual(calls,[]);
    rejected++;
}
for(let i=0;i<commands.length;i++) {
    const {start,calls}=simulate(pack,undefined,i);
    assert.throws(start,/simulated check failure/);
    assert.deepEqual(calls,commands.slice(0,i+1));
    rejected++;
}
function reject(mutate) {
    const {start,calls}=simulate(pack,mutate);
    assert.throws(start,assert.AssertionError);
    assert.deepEqual(calls,commands.slice(0,4),'Bad evidence reached the packager');
    rejected++;
}
for(const name of mock.keys()) {
    reject(data=>data.delete(name));
    if(name.endsWith('.jar'))reject(data=>data.set(name,Buffer.from('changed')));
}
reject(data=>data.get(index).cases.pop());
reject(data=>data.get(readRecord).reverse());
reject(data=>data.get(readRecord).pop());
reject(data=>data.get(readRecord)[1].sha256['soilreadcompat.jar']=data.get(readRecord)[2].sha256['soilreadcompat.jar']);
for(const i of [0,1,2]) {
    const row=data=>data.get(readRecord)[i];
    reject(data=>row(data).runs.pop());
    reject(data=>row(data).sha256[core]='e'.repeat(64));
    reject(data=>row(data).policy[2]='trusted-mods=soilreadcompat');
    reject(data=>row(data).mods.push('unknown.jar'));
    reject(data=>row(data).sha256['soilreadcompat.jar']=modSha256);
    for(const j of [0,1]) {
        const run=data=>row(data).runs[j];
        for(const key of Object.keys(mock.get(readRecord)[i].runs[j]))
            reject(data=>delete run(data)[key]);
        for(const key of ['hooks','wrongThread','decodeErrors','writes'])
            reject(data=>run(data)[key]++);
        reject(data=>run(data).raw='changed');
        reject(data=>run(data).result=i===0?'supplier':'original');
        reject(data=>run(data).parallelReads=i!==0);
        reject(data=>run(data).chunkDecodes=i===0?0:1);
    }
}
reject(data=>data.get(index).cases[1]=data.get(index).cases[0]);
reject(data=>data.get(index).forge='47.4.0');
reject(data=>data.get(plugins).pluginBridge='0.1.4');
reject(data=>data.get(plugins).profiles.pop());
reject(data=>data.get(plugins).sha256[core]=probeSha256);
reject(data=>delete data.get(suite+'launch.json').setupSha256);
reject(data=>data.get(suite+'bypass.json').setupSha256=sha256['soil-server-setup.jar']);
reject(data=>data.get(suite+'tracking/baseline.json').sha256[core]=modSha256);
reject(data=>data.get(suite+'tracking/auto.json').mode='guard');
reject(data=>data.get(suite+'tracking/disabled.json').passed=false);
reject(data=>data.get(suite+'tracking/guard.json').sha256[core]=probeSha256);
reject(data=>data.get(suite+'reads-disabled.json').sha256[probe]=modSha256);
reject(data=>data.get(dropRecord).runs.pop());
reject(data=>data.get(dropRecord).unique--);
reject(data=>data.get(dropRecord).sha256[probe]=modSha256);
reject(data=>data.get(dropRecord).runs[0].regionalDropTicks=1);
reject(data=>data.get(dropRecord).runs[0].wrongOwner=1);
reject(data=>data.get(dropRecord).runs[1].overlap=1);
reject(data=>data.get(dropRecord).runs[1].fluidCalls--);
reject(data=>data.get(dropRecord).runs[1].updates=0);
for(const key of ['expires','falls','extinguishes','pushes','swaps','restores','limits','mergeReturns',
    'modItemWrongOwner','fluidWrongOwner','frictionWrongOwner','expireWrongOwner','propertyWrongOwner',
    'limitWrongOwner','mergeWrongOwner','mountedWrongOwner','ignitions','fireChecks','fireWrongOwner',
    'contactWrongOwner','speedWrongOwner','shapeWrongOwner','typeWrongOwner',
    'wades','wetChecks','animalFriction','travelWrongOwner','drownChecks','drownWrongOwner',
    'wetBreaths','dryBreaths','breathWrongOwner','wallChecks','wallShapes','wallWrongOwner','equips',
    'unequips','equipmentWrongOwner','attributeReads','attributeEvents','pathSamples','pathRegional','pathCases',
    'pathCallbacks','pathWrongOwner','pathMismatches'])
    reject(data=>data.get(dropRecord).runs[1][key]++);
reject(data=>data.get(dropRecord).runs[0].pathRegional=0);
for(const key of ['contacts','shapes','speeds','typeReads'])
    reject(data=>data.get(dropRecord).runs[0][key]=0);
reject(data=>data.get(dropRecord).runs[0].mountedTicks=0);
reject(data=>Object.assign(data.get(dropRecord).runs[0],{mergeHeads:0,mergeReturns:0}));
reject(data=>Object.assign(data.get(dropRecord).runs[0],{swaps:0,restores:0,limits:0}));
reject(data=>data.get(dropRecord).runs[0].extra=true);
console.log('PASS both release paths and',rejected,'invalid commands, failed stages or mixed builds rejected');

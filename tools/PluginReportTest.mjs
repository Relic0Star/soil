// Synthetic input only. Do not replace the published report or its source data.
import assert from 'node:assert/strict';
import {cases} from '../test/integration/cases.mjs';
import {loadTrials,profiles,regression,selectedPlugins,utilityMods} from '../plugin-bridge/test/common-profiles.mjs';
import {expectedRegistry,expectedEdit} from '../plugin-bridge/test/registry-proof.mjs';
import {expectedInteractions,interactionChecks} from '../plugin-bridge/test/interaction-proof.mjs';
import {audienceCounts} from '../plugin-bridge/test/viewer-proof.mjs';
import {renderPluginReport} from './PluginReport.mjs';

const core='regionforge-1.20.1-0.5.9.jar';
const index={version:'0.5.9',game:'1.20.1',forge:'47.4.32',java:17,modSha256:'1'.repeat(64),
    cases:cases().map(({id})=>({id}))};
const health=()=>[100,1200].map(window=>({window,samples:window,gaps:0,tps:20,intervalMs:50,intervalP95:53,
    intervalMax:71,intervalOver100:0,workMs:20,workP95:30,workMax:40,workOver56:0}));
function load(restart,i) {
    return {restart,sessions:24,transfers:restart?0:12,commands:Array(432).fill(10+i),authentication:Array(24).fill(20+i),
        windows:Array.from({length:6},()=>({ticks:105,rows:health()})),balancesVerified:24,
        messagesReceived:144,movementChecks:144,liveClients:24,joinHealth:health()};
}
function profile(mode) {
    const plugins=selectedPlugins(loadTrials.includes(mode)?'full-stack':mode).map(p=>p.name);
    const cacheOff=loadTrials.includes(mode)||mode==='authme'||mode==='authme-legacy';
    const mixed=mode==='full-utility';
    return {mode,plugins,authMeInventoryDependency:!plugins.some(n=>n.startsWith('AuthMe-'))?null:
        mode==='authme-legacy'?'PacketEvents':'ProtocolLib',
        ...(mixed?{forgeMods:Object.keys(utilityMods()).map(n=>n.slice('mods/'.length))}:{}),
        starts:[false,true].map(restart=>({restart,code:0,platformWarnings:mode.startsWith('cmilib')?0:1,
            checks:mixed?['four-mod-strict-dimension-guard']:['all-enabled',...cacheOff?['authme-sqlite-cache-off']:[]]}))};
}
const evidence={
    regionForge:'0.5.9',pluginBridge:'0.1.5',minecraft:'1.20.1',forge:'47.4.32',java:17,
    sha256:{[core]:index.modSha256,'soil-plugins-installer.jar':'2'.repeat(64),'soil-server-setup.jar':'3'.repeat(64),
        'soil-plugins-1.20.1-0.1.5.jar':'4'.repeat(64),'soil-runtime-1.20.1-0.1.5.jar':'5'.repeat(64)},
    profiles:profiles.map(profile),
    crowd:loadTrials.map((mode,i)=>({...profile(mode),load:[load(false,i),load(true,i)]})),
    authFailures:{rejected:Array(5).fill('test')},
    regressions:regression.map(([fixture,run])=>({fixture,run,code:0,checks:fixture==='worldedit'?68:(fixture==='bridge'?interactionChecks:0)+(run==='returning'?85:84),
        ...(fixture==='worldedit'?{editedContainers:expectedEdit}:{}),
        strictPass:fixture!=='extras',platformWarnings:fixture==='extras'?1:0,
        ...(fixture==='bridge'?{registry:expectedRegistry(run==='returning'),audience:audienceCounts,interactions:expectedInteractions}:{})}))
};
const runs=['steady','walk','farm'].flatMap(kind=>['forgeperms','luckperms'].map(mode=>{
    const moving=kind!=='steady',windows=moving?12:6,farm=kind==='farm';
    return {kind,mode,clients:moving?40:24,windows,minTps:19.94,highestWorkP95Ms:31,
        maxIntervalMs:farm?101:56,intervalsOver100Ms:farm?1:0,slowestBatchMs:92,commandReplies:840,asyncPermissionReplies:192,
        ...(moving?{blocksPerPlayer:192,confirmedCrossings:480,corrections:0}:{}),
        ...(farm?{cows:240,hoppers:40,items:12800,transferred:3300}:{}),
        samples:Array.from({length:windows},(_,i)=>({tps:19.94,workP95:31,intervalMax:farm&&!i?101:56,
            intervalOver100:farm&&!i?1:0}))};
}));
const page=renderPluginReport(evidence,index,runs);
for(const value of ['Soil 0.5.9','兼容层 0.1.5','PacketEvents','ProtocolLib','protectInventory','CMI 本体尚未测试',
        '24 个客户端','12 种组合','15 次基础回归','14 次严格通过','八插件与四个 Forge 模组',
        '40 人移动与农场 · Forge','40 人跨区移动 · Bukkit','24 人常规指令 · Forge','12,800 件物品',
        expectedRegistry(true).nativeBlock,'<code>stone</code>','<code>dirt</code>',...Object.values(evidence.sha256)])
    assert.ok(page.includes(value),value);
assert.doesNotMatch(page,/<script\b|0\.1\.4\b|undefined|NaN|Infinity/);
assert.equal(page.match(/<details class="sample">/g).length,4);
assert.equal(page.match(/<figure data-picture/g).length,2);
assert.equal(page.match(/<details class="activity">/g).length,6);

let rejected=0;
function reject(change) {
    const [data,meta,loads]=structuredClone([evidence,index,runs]);
    change(data,meta,loads);
    assert.throws(()=>renderPluginReport(data,meta,loads),assert.AssertionError);
    rejected++;
}
reject((_,__,v)=>v.pop());
reject((_,__,v)=>v[0]=v[1]);
reject((_,__,v)=>v[2].samples.pop());
reject((_,__,v)=>v[2].maxIntervalMs++);
reject((_,__,v)=>v[0].samples[1].tps=18);
reject((_,__,v)=>v[2].clients=24);
reject((_,__,v)=>v[4].intervalsOver100Ms++);
reject((_,__,v)=>v[4].hoppers='<script>');
reject(p=>p.pluginBridge='0.1.4');
reject(p=>p.regionForge='0.5.8');
reject((p,m)=>m.forge='47.4.0');
reject((p,m)=>m.cases.pop());
reject((p,m)=>m.cases[0]=m.cases[1]);
reject(p=>p.sha256[core]='6'.repeat(64));
reject(p=>delete p.sha256['soil-server-setup.jar']);
reject(p=>p.profiles.pop());
reject(p=>p.profiles[0].starts[1].restart=false);
reject(p=>p.profiles.find(s=>s.mode==='full-utility').forgeMods.pop());
reject(p=>p.profiles.find(s=>s.mode==='full-utility').starts[0].checks=[]);
reject(p=>p.profiles.find(s=>s.mode==='authme-legacy').authMeInventoryDependency='ProtocolLib');
reject(p=>p.crowd[0].plugins.pop());
for(const index of [0,1]) {
    reject(p=>p.crowd[index].starts[1-index].checks.pop());
    reject(p=>p.profiles.find(s=>s.mode==='authme').starts[index].checks.pop());
    reject(p=>p.profiles.find(s=>s.mode==='authme-legacy').starts[index].checks.push('authme-sqlite-cache-off'));
    reject(p=>p.profiles.find(s=>s.mode==='full-stack').starts[index].checks.push('authme-sqlite-cache-off'));
}
reject(p=>p.crowd[0].load[1].commands.pop());
reject(p=>p.crowd[1].load=p.crowd[0].load);
reject(p=>p.regressions.find(s=>s.fixture==='extras').strictPass=true);
reject(p=>p.regressions.find(s=>s.fixture==='extras').platformWarnings=0);
reject(p=>p.regressions[1].audience.replacement=0);
for(const key of Object.keys(expectedEdit))reject(p=>delete p.regressions.find(s=>s.fixture==='worldedit').editedContainers[key]);
reject(p=>p.regressions.find(s=>s.fixture==='worldedit').checks--);
reject(p=>p.regressions[1].run='first');
for(const i of [0,1]) {
    reject(p=>delete p.regressions[i].registry);
    reject(p=>delete p.regressions[i].interactions);
    reject(p=>p.regressions[i].checks--);
    for(const key of Object.keys(expectedInteractions))reject(p=>p.regressions[i].interactions[key]++);
    for(const key of Object.keys(expectedRegistry(i===1)))reject(p=>delete p.regressions[i].registry[key]);
}
console.log('PASS simulated current plugin report and',rejected,'invalid records rejected');

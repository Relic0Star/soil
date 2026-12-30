// Run with plain Node. No game installation, NBT packages or release output.
import assert from 'node:assert/strict';
import {createHash} from 'node:crypto';
import fs from 'node:fs';
import {cases} from '../../test/integration/cases.mjs';
import {inspectMixedChunk,mixedWorld,checkMixedLog,mixedEvidence,checkMixedLocal,checkMixedReport,
    startChecks,commandChecks,stateCheck,savedCheck,stopChecks} from './mixed-proof.mjs';

let rejected=0;
function reject(fn){
    assert.throws(fn,{name:'AssertionError'});
    rejected++;
}
function corrupt(source,check,changes){
    for(const change of changes){
        const bad=JSON.parse(JSON.stringify(source));
        change(bad);
        reject(()=>check(bad));
    }
}
function chunk(size){
    const bits=Math.max(4,Math.ceil(Math.log2(size))),per=Math.floor(64/bits);
    const palette=Array.from({length:size},()=>({Name:'minecraft:air'}));
    palette[size-3]={Name:'create:andesite_casing'};
    palette[size-2]={Name:'farmersdelight:stove',Properties:{facing:'north'}};
    palette[size-1]={Name:'minecraft:chest',Properties:{facing:'west'}};
    const data=Array.from({length:Math.ceil(4096/per)},()=>[0,0]);
    // Independently pack signed 32-bit halves, including a straddling value
    // for 6-bit palettes and the jump to a fresh long for 5-bit palettes.
    for(const [pos,n] of [[34,size-3],[35,size-2],[36,size-1]]){
        const word=data[Math.floor(pos/per)],offset=(pos%per)*bits;
        if(offset>=32)word[0]|=n<<(offset-32);
        else{
            word[1]|=n<<offset;
            if(offset+bits>32)word[0]|=n>>>(32-offset);
        }
    }
    return {Status:'minecraft:full',DataVersion:3465,xPos:0,zPos:0,sections:[{Y:5,block_states:{palette,data}}],
        block_entities:[{id:'minecraft:chest',x:4,y:80,z:2,Items:[{Slot:5,id:'create:andesite_alloy',Count:11}]}]};
}
const disk=inspectMixedChunk(chunk(4));
for(const n of [16,17,32,63,129,257,4096])assert.deepEqual(inspectMixedChunk(chunk(n)),disk);
const states=c=>c.sections[0].block_states;
const chest=c=>c.block_entities[0];
corrupt(chunk(4),inspectMixedChunk,[
    c=>c.Status='minecraft:empty',c=>c.DataVersion++,c=>c.xPos++,c=>c.zPos--,c=>c.sections[0].Y--,
    c=>c.sections.push(c.sections[0]),c=>states(c).palette[1].Name='minecraft:stone',
    c=>states(c).palette[2].Properties.facing='east',c=>states(c).palette[3].Properties.facing='south',
    c=>states(c).data[2][1]=0,c=>states(c).data[2][1]|=15<<8,c=>states(c).data.pop(),
    c=>states(c).data[2][0]=2**31,c=>states(c).data[2].pop(),c=>chest(c).x++,c=>chest(c).z++,
    c=>chest(c).y--,c=>chest(c).id='minecraft:barrel',c=>c.block_entities.push(chest(c)),
    c=>chest(c).Items=[],c=>chest(c).Items.push(chest(c).Items[0]),c=>chest(c).Items[0].Slot--,
    c=>chest(c).Items[0].Count++,c=>chest(c).Items[0].id='minecraft:iron_ingot'
]);

const checks=[...startChecks,...commandChecks,stateCheck,savedCheck,...stopChecks];
const log=['ModLauncher starting: java version 17.0.10','minecraft (1.20.1)','forge (47.4.32)','regionforge (0.5.9)',
    ...['clumps','ferritecore','farmersdelight','jade','modernfix','balm','waystones','create'].map(id=>' -> : '+id+' (1)'),
    ...checks].join('\n');
checkMixedLog(log);
for(const value of ['17.0.10','minecraft (1.20.1)','forge (47.4.32)','regionforge (0.5.9)',' : create (',...checks])
    reject(()=>checkMixedLog(log.replace(value,'')));
for(const tail of ['Done (','SEVERE: problem','/ERROR]','/FATAL]','example joined the game'])
    reject(()=>checkMixedLog(log+'\n'+tail));
reject(()=>checkMixedLog(savedCheck+'\n'+log.replace(savedCheck,'')));
reject(()=>mixedWorld('../bad'));

const sha=s=>createHash('sha256').update(s).digest('hex');
const locked=p=>JSON.parse(fs.readFileSync(new URL('../../test/integration/'+p+'.json',import.meta.url),'utf8'));
const core='regionforge-1.20.1-0.5.9.jar';
const mods=[...locked('mods'),...locked('create')].map(m=>m.filename);
const hashes=names=>Object.fromEntries(names.map(n=>[n,sha(n)]));
const common={minecraft:'1.20.1',forge:'47.4.32',java:17,regionForge:'0.5.9',pluginBridge:'0.1.5',
    sha256:hashes([core,'soil-plugins-1.20.1-0.1.5.jar','soil-runtime-1.20.1-0.1.5.jar',
        'test-soilcheck.jar','test-interop.jar','test-bukkit.jar','test-spigot.jar','test-paper.jar'])};
const create={mode:'create',sha256:hashes([core,...mods])};
const index={version:'0.5.9',game:'1.20.1',forge:'47.4.32',java:17,modSha256:sha(core),
    cases:cases().map(({id})=>({id,sha256:id==='create'?sha(JSON.stringify(create)):sha(id)}))};
const indexedCreate=v=>v.index.cases.find(t=>t.id==='create');
const evidence=mixedEvidence(JSON.stringify(common),index,JSON.stringify(create));
const world=mixedWorld('local-trial'),local={world,sha256:evidence.files,
    results:[false,true].map(restart=>({restart,code:0,checks,disk}))};
const validateLocal=value=>checkMixedLocal(value,world,evidence.files);
validateLocal(local);
corrupt(local,validateLocal,[v=>v.world+='-other',v=>v.results.reverse(),v=>v.results.pop(),v=>v.results[0].code=1,
    v=>v.results[0].checks.pop(),v=>v.results[1].disk.chest.count--,v=>delete v.sha256['plugins/test-paper.jar'],
    v=>v.sha256['mods/'+mods[0]]=sha('different'),v=>v.sha256['plugins/unexpected.jar']=sha('extra')]);
const validateEvidence=v=>mixedEvidence(JSON.stringify(v.common),v.index,JSON.stringify(v.create));
corrupt({common,index,create},validateEvidence,[v=>v.common.pluginBridge='0.1.4',v=>v.common.regionForge='0.5.8',
    v=>v.common.java=21,v=>v.index.cases.pop(),v=>v.index.cases.reverse(),v=>indexedCreate(v).sha256=sha('stale'),
    v=>v.index.modSha256=sha('wrong-core'),v=>v.common.sha256[core]=sha('wrong-core'),
    v=>delete v.common.sha256['test-soilcheck.jar'],v=>v.create.sha256[mods[0]]=sha('wrong-mod'),
    v=>{delete v.create.sha256[mods[0]];indexedCreate(v).sha256=sha(JSON.stringify(v.create))}]);
const validateReport=value=>checkMixedReport(value,evidence);
validateReport(evidence.summary);
assert.equal(evidence.summary.commonSha256,sha(JSON.stringify(common)));
reject(()=>validateReport(mixedEvidence(JSON.stringify(common)+'\n',index,JSON.stringify(create)).summary));
assert.equal(evidence.summary.forgeMods.length,8);
assert.equal(evidence.summary.plugins.length+evidence.summary.testPlugins.length,9);
assert.ok(!JSON.stringify(evidence.summary).includes(world));
corrupt(evidence.summary,validateReport,[v=>v.commonSha256=sha('stale'),v=>v.inventorySha256=sha('wrong'),
    v=>v.modManifestSha256=sha('stale'),v=>v.runs[1].anvil.chest.slot++,v=>v.runs[0].code=1,
    v=>v.runs.pop(),v=>v.plugins.push('unknown'),v=>v.clientLogins=1,v=>v.machine='private',v=>v.runs[0].user='private']);
console.log('PASS mixed packed blocks, chest, logs and public evidence ('+rejected+' rejected corruptions)');

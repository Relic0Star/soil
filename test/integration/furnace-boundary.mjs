// Hold a real furnace frame after publication of 199. Only the owner may smelt.
import assert from 'node:assert/strict';
import {createHash} from 'node:crypto';
import fs from 'node:fs';
import path from 'node:path';
import {openTestSave} from './anvil.mjs';
import {checkFixture} from './forge-matrix.mjs';
import {lab,nums} from './lab.mjs';
import {savedBlock} from './saved-block.mjs';
import {preflight} from './test-policy.mjs';

const [dir,profile,option,...extra]=process.argv.slice(2);
const withdraw=option==='--withdraw', checkpoint=option==='--checkpoint', rebind=option==='--rebind';
const invalidated=withdraw||rebind;
assert.ok(dir && /^[a-z0-9-]{1,30}$/.test(profile??'') && (option===undefined||withdraw||checkpoint||rebind) && !extra.length,
    'node test/integration/furnace-boundary.mjs <v2-probe> <fresh profile> [--withdraw|--checkpoint|--rebind]');
const root=fs.realpathSync(dir), file=name=>path.join(root,name), world='rf-furnacepulse-'+profile;
const jars=['regionforge-1.20.1-0.5.9.jar','regionforgeprobe.jar'];
const hashes=Object.fromEntries(jars.map(jar=>[jar,createHash('sha256')
    .update(fs.readFileSync(new URL('../../build/'+jar,import.meta.url))).digest('hex')]));
function check(){
    preflight(root);
    assert.deepEqual(checkFixture(root,'v2-probe',...jars),hashes);
}
function privateFile(name){
    const p=file(name), stat=fs.lstatSync(p);
    assert.ok(stat.isFile() && stat.nlink===1 && fs.realpathSync(p)===p,name);
    return p;
}
privateFile('.regionforge-test-only');
check();
const original=fs.readFileSync(privateFile('server.properties')), agreement=fs.readFileSync(privateFile('eula.txt'));
assert.match(agreement.toString(),/^eula=true\s*$/mi);
assert.ok(!fs.lstatSync(file('test-results/'+world+'-1.log'),{throwIfNoEntry:false}),'Use a fresh profile');

const sites=[[-382,80,-382],[386,80,386]];
const ready='execute if loaded '+sites[0].join(' ')+' if loaded '+sites[1].join(' ')+' run say RF_OVENS_LOADED';
function rows(log,kind){
    const prefix='RF_PULSE_'+kind;
    return log.split(/\r?\n/).filter(line=>line===prefix||line.startsWith(prefix+' ')).map(line=>({
        ...nums(line),side:line.match(/\bside=(\S+)/)?.[1],thread:line.match(/\bthread=(\S+)/)?.[1]
    }));
}
function flushTick(out){
    assert.match(out,/Saved the game/);
    const ticks=[...out.matchAll(/The time is (\d+)/g)].map(m=>Number(m[1]));
    assert.ok(ticks.length===2 && ticks[0]===ticks[1],'forced save crossed a game tick');
    return ticks[0];
}
function proof(log,observedMs){
    assert.doesNotMatch(log,/RF_PULSE_FAILED/);
    function one(kind){
        const records=rows(log,kind);
        assert.equal(records.length,1,kind);
        return records[0];
    }
    const {owner}=one('ARMED'), held=one('HELD'), release=one('RELEASE'), resumed=one('RESUMED');
    one('COMPLETE');
    assert.ok(owner>0 && held.worker>0 && held.worker!==owner && resumed.worker===held.worker);
    assert.equal(resumed.thread,held.thread);
    assert.equal(resumed.timeout,0);
    const blockedNs=release.ns-held.ns;
    assert.ok(blockedNs>=500_000_000 && resumed.ns>=release.ns && observedMs>=500);
    const samples=rows(log,'SAMPLE'), frames=rows(log,'FRAME');
    const removed=samples.find(s=>s.aOre===0 && s.aIron===0);
    assert.equal(!!removed,withdraw,'unexpected input removal');
    if(!rebind)assert.equal(rows(log,'REBIND').length,0,'unexpected owner rebind');
    if(!checkpoint)assert.equal(rows(log,'CHECKPOINT').length,0,'unexpected checkpoint');
    const rebound=rebind ? one('REBIND') : undefined;
    const end=removed?.ns??rebound?.ns??release.ns;
    const inside=samples.filter(s=>s.held===1 && s.ns<end);
    const first=inside.find(s=>s.aCook===199), last=inside.at(-1);
    assert.ok(first && first.ns>=held.ns && last.ns<=release.ns && last.ns-first.ns>=500_000_000,
        'Need 500 ms between owner observations of the blocked furnace');
    const frozen=samples.filter(s=>s.ns>=first.ns && s.ns<end);
    for(const s of frozen){
        assert.equal(s.held,1);
        assert.deepEqual([s.aCook,s.aBurn,s.aOre,s.aFuel,s.aIron],[199,1402,1,0,0],
            'A crossed the recipe boundary while its worker was held at tick '+s.tick);
    }
    const bProgress=frozen.filter(s=>s.bIron===0).map(s=>s.bCook);
    assert.ok(new Set(bProgress).size>=2 && last.bIron===1,'B must advance and finish during the stall');
    const bDone=samples.find(s=>s.bIron===1), aDone=samples.find(s=>s.aIron===1);
    assert.ok(bDone?.ns<end,'B must finish before withdrawal, rebind or release');
    const snapshot=checkpoint ? one('CHECKPOINT') : undefined;
    if(snapshot){
        const {tick,beginNs,ns}=snapshot, at=frozen.find(s=>s.tick===tick);
        assert.ok(snapshot.owner===owner && at?.bIron===1 && bDone.ns<beginNs && beginNs<=at.ns
            && beginNs-first.ns>=500_000_000 && beginNs<=ns && ns<release.ns,'checkpoint outside the observed hold');
        snapshot.ovens=JSON.parse(log.match(/^RF_PULSE_CHECKPOINT .* ovens=(.+)$/m)[1]);
        assert.equal(snapshot.ovens.length,2);
        for(const [i,b] of snapshot.ovens.entries()){
            assert.deepEqual([b.id,b.x,b.y,b.z,b.last,b.CookTimeTotal],['minecraft:furnace',...sites[i],tick,200]);
            assert.deepEqual([b.CookTime,b.BurnTime],i ? [0,at.bBurn] : [199,1402]);
            assert.deepEqual(b.Items,[{Slot:i ? 2 : 0,id:i ? 'minecraft:iron_ingot' : 'minecraft:iron_ore',Count:1}]);
            assert.deepEqual(b.RecipesUsed,i ? {'minecraft:iron_ingot_from_smelting_iron_ore':1} : {});
        }
    }
    if(withdraw){
        assert.ok(!aDone && removed.held===1 && removed.ns<release.ns,'stale recipe completed');
        const cleared=samples.find(s=>s.ns>=removed.ns && s.aCook===0);
        assert.ok(cleared?.held===1 && cleared.ns<release.ns && cleared.tick<=removed.tick+1,'late invalidation');
    }
    else if(rebind){
        const at=samples.find(s=>s.tick===rebound.tick), next=samples.find(s=>s.tick===rebound.tick+1);
        assert.ok(rebound.owner===owner && rebound.ns<=at?.ns && at.held===1 && next?.held===1 && next.ns<release.ns,
            'rebind and next owner tick must both occur during the hold');
        assert.deepEqual([at.aCook,at.aBurn,at.aOre,at.aFuel,at.aIron],[199,1402,1,0,0],'rebind changed furnace data');
        assert.deepEqual([next.aCook,next.aBurn,next.aOre,next.aFuel,next.aIron],[0,1401,0,0,1],
            'first owner tick after rebind while worker held: cook='+next.aCook+' burn='+next.aBurn+' iron='+next.aIron);
        assert.equal(aDone,next);
    }else assert.ok(aDone?.ns>=resumed.ns,'missing or mistimed recipe completion');
    const burns=rows(log,'BURN');
    assert.deepEqual(burns.map(b=>b.side),withdraw ? ['B'] : ['B','A']);
    for(const [i,b] of burns.entries()){
        const s=i ? aDone : bDone;
        assert.ok(b.owns===1 && b.writer>0 && b.writer!==held.worker && b.tick===s.tick && b.ns<=s.ns);
        if(i && !rebind)assert.ok(b.ns>=resumed.ns);
        else assert.ok(b.ns>(i ? rebound.ns : held.ns) && b.ns<release.ns);
    }
    assert.ok(samples.length>=6 && samples.slice(-6).every(s=>s.ns>=release.ns && s.aIron===(withdraw ? 0 : 1) && s.bIron===1));
    for(const s of samples.slice(-6)){
        assert.ok(s.ns>=resumed.ns,'sample before worker return');
        assert.deepEqual([s.held,s.pending,s.ready,s.running,s.stepDelta,s.commitDelta,s.skipDelta],
            [0,0,0,0,invalidated ? 12 : 13,invalidated ? 1 : 2,invalidated ? 1 : 0],
            'need six owner samples after terminal delivery at tick '+s.tick);
    }
    for(const [i,s] of samples.entries()){
        assert.equal(s.owner,owner);
        assert.ok(Number.isSafeInteger(s.tick) && Number.isSafeInteger(s.ns) && [0,1].includes(s.held));
        if(s.held)assert.ok(s.pending>=1 && s.running>=1 && s.skipDelta===0,
            'in-flight furnace retired before worker release at tick '+s.tick);
        const prev=samples[i-1];
        if(prev)assert.ok(s.tick===prev.tick+1 && s.ns>prev.ns,'missing or duplicate owner sample');
        let applied=0;
        for(const [side,seed] of [['a',197],['b',188]]){
            const cook=s[side+'Cook'], iron=s[side+'Iron'], burn=s[side+'Burn'];
            if(side==='a' && removed && s.ns>=removed.ns){
                // DedicatedServer handles this console edit between the block tick and END.
                const edited=s===removed;
                assert.deepEqual([cook,iron,s.aOre,s.aFuel,burn],edited ? [199,0,0,0,1402] : [0,0,0,0,prev.aBurn-1],
                    'removed ore resumed cooking');
                applied+=1; // The step to 199 had already been consumed.
                continue;
            }
            assert.ok(iron===0 || iron===1);
            assert.equal(s[side+'Ore']+iron,1);
            assert.equal(s[side+'Fuel'],0);
            assert.ok(iron ? cook===0 : cook>=seed && cook<200);
            const progress=cook+200*iron, wasDone=prev?.[side+'Iron'];
            const before=prev ? prev[side+'Cook']+200*wasDone : seed;
            assert.ok(progress===before || progress===before+1,'invalid progress '+side+' tick '+s.tick);
            assert.equal(burn,wasDone ? prev[side+'Burn']-1 : 1601-progress,'fuel drift '+side+' tick '+s.tick);
            applied+=Math.max(0,Math.min(progress,199)-seed-1);
        }
        assert.equal(s.applied,applied,'owner did not consume the expected regional credits');
    }
    assert.equal(frames.length,invalidated ? 12 : 13);
    for(const [side,cell,seed] of [['A',-24,197],['B',24,188]]){
        const events=frames.filter(f=>f.side===side);
        assert.equal(events.length,invalidated && side==='A' ? 1 : 199-seed,side);
        for(const [i,f] of events.entries()){
            assert.deepEqual([f.x,f.z,f.step,f.windows],[cell,cell,i+1,1]);
            assert.equal(f.progress,Math.min(199,seed+2+i));
            assert.equal(f.burn,1601-f.progress);
            assert.equal(f.abandoned,0,'abandoned furnace frame ran again');
            assert.match(f.thread,/^RegionForge-Clock-\d+$/);
            assert.ok(f.worker>0 && f.worker!==owner && f.ns>=f.beginNs && f.beginNs>=(i ? events[i-1].ns : 0));
        }
        if(side==='A'){
            assert.equal(events[0].worker,held.worker);
            assert.equal(events[0].thread,held.thread);
            assert.ok(events[0].ns<=held.ns);
            if(!invalidated){
                assert.ok(events[1].beginNs>=resumed.ns && events[1].beginNs<=burns[1].ns);
                assert.ok(samples.at(-6).ns>=events[1].ns,'need six samples after the final worker step');
            }
        }else{
            const concurrent=events.filter(f=>f.beginNs>=held.ns && f.ns<=burns[0].ns);
            assert.ok(concurrent.length>=2 && concurrent.every(f=>f.worker!==held.worker));
            assert.ok(events.at(-1).beginNs<=burns[0].ns);
        }
    }
    return {owner,held,release,resumed,observedMs,blockedNs,sampledNs:last.ns-first.ns,checkpoint:snapshot,rebind:rebound,
        bProgress,bDoneTick:bDone.tick,aDoneTick:aDone?.tick??null,withdrawalTick:removed?.tick??null,frames,burns,samples};
}

function audit(){
    const disk=openTestSave(root,world);
    const ovens=sites.map(([x,y,z])=>{
        const chunk=disk.read('','region',x>>4,z>>4);
        assert.equal(savedBlock(chunk,x,y,z).Name,'minecraft:furnace');
        const found=chunk.block_entities.filter(b=>b.id==='minecraft:furnace' || b.x===x&&b.y===y&&b.z===z);
        assert.equal(found.length,1);
        const b=found[0];
        assert.deepEqual([b.id,b.x,b.y,b.z,b.CookTime],['minecraft:furnace',x,y,z,0]);
        const empty=withdraw && x===sites[0][0];
        assert.deepEqual(b.Items,empty ? [] : [{Slot:2,id:'minecraft:iron_ingot',Count:1}]);
        assert.deepEqual(b.RecipesUsed,empty ? {} : {'minecraft:iron_ingot_from_smelting_iron_ore':1});
        return {x,y,z,cook:b.CookTime,items:b.Items,recipes:b.RecipesUsed};
    });
    for(const chunk of disk.entityChunks())for(const e of chunk.Entities)
        assert.ok(e.id!=='minecraft:item' || !['minecraft:iron_ore','minecraft:iron_ingot'].includes(e.Item?.id),
            'Unexpected loose ore or ingot');
    return ovens;
}

async function exercise({n,batch,until,wait,text,delay}){
    if(!n)await batch(sites.map(([x,,z])=>'forceload add '+x+' '+z));
    await until(ready,out=>out.includes('[Server] RF_OVENS_LOADED'));
    let result={};
    if(!n){
        const start=text().length;
        await batch('rfpulse warm');
        await wait('RF_PULSE_WARM',start,6000);
        const initial=await until('regionforge status',out=>nums(out).clockPending===0);
        assert.match(initial,/\bindependentFurnaces=true\b/);
        assert.deepEqual([nums(initial).cookFrames,nums(initial).cookSteps],[0,0]);
        const from=text().length;
        const time='time query gametime';
        let observedMs,seedTick;
        try{
            if(checkpoint){
                // Clear the placement dirty flag before A receives a regional step.
                seedTick=flushTick(await batch(['save-off',time,'rfpulse arm','save-all flush',time]));
            }else await batch('rfpulse arm');
            await wait('RF_PULSE_HELD ',from,4000);
            const observed=performance.now();
            for(;;){
                const log=text().slice(from);
                assert.doesNotMatch(log,/RF_PULSE_(?:RESUMED|FAILED)/);
                const held=rows(log.slice(0,log.lastIndexOf('\n')),'SAMPLE').filter(s=>s.held===1);
                const early=held.find(s=>s.aIron!==0);
                assert.ok(!early,'A crossed the recipe boundary while its worker was held at tick '+early?.tick);
                const first=held.find(s=>s.aCook===199), last=held.at(-1);
                observedMs=performance.now()-observed;
                if(first && last.bIron===1 && last.ns-first.ns>=500_000_000 && observedMs>=500)break;
                assert.ok(observedMs<6000,'B failed to finish during a 500 ms observed hold');
                await delay(20);
            }
            if(checkpoint){
                const tick=flushTick(await batch([time,'save-all flush','rfpulse checkpoint',time]));
                await wait('RF_PULSE_CHECKPOINT ',from,4000);
                const log=text().slice(from), seed=rows(log,'SAMPLE')[0];
                assert.deepEqual([seed.tick,seed.aCook,seed.aBurn,seed.aOre,seed.aIron,seed.applied],[seedTick,197,1404,1,0,0]);
                assert.ok(seedTick<tick && rows(log,'CHECKPOINT')[0]?.tick===tick,'missed checkpoint window');
                assert.doesNotMatch(log,/RF_PULSE_(?:RESUMED|FAILED)/);
            }
            if(withdraw){
                await batch('data remove block '+sites[0].join(' ')+' Items[{Slot:0b}]');
                await until('regionforge status',out=>nums(out).cookInvalidations===1,2000);
                await wait(' aOre=0 aFuel=0 aIron=0',from,2000);
            }
            if(rebind){
                const out=await batch('rfpulse rebind');
                assert.doesNotMatch(out,/RF_PULSE_FAILED/);
                const [event]=rows(out,'REBIND');
                assert.ok(event,'missing owner rebind');
                // Wait for owner ticks even if a stale lease keeps A at 199 until release.
                await wait('RF_PULSE_SAMPLE tick='+(event.tick+2)+' ',from,2000);
            }
        }finally{
            if(checkpoint)assert.match(await batch(['rfpulse release','save-on','regionforge autosave']),/\bpaused=false\b/);
            else await batch('rfpulse release');
        }
        await wait('RF_PULSE_COMPLETE',from,6000);
        await wait('RF_PULSE_RESUMED ',from,2000);
        await batch('regionforge status');
        result=proof(text().slice(from),observedMs);
    }
    const data=await batch(sites.map(p=>'data get block '+p.join(' ')));
    const live=sites.map(pos=>{
        const lines=data.split(/\r?\n/).filter(line=>line.includes(pos.join(', ')+' has the following block data: '));
        assert.equal(lines.length,1);
        const cook=Number(lines[0].match(/\bCookTime: (\d+)s?\b/)?.[1]);
        assert.equal(cook,0);
        const items=lines[0].match(/\bItems: (\[[^\]]*\])/)?.[1];
        assert.equal(items,withdraw && pos===sites[0] ? '[]' : '[{Slot: 2b, id: "minecraft:iron_ingot", Count: 1b}]');
        return {pos,cook,items};
    });
    const status=nums(await until('regionforge status',out=>nums(out).clockPending===0,4000));
    for(const key of ['errors','decodeErrors','modErrors','clockErrors','cookRejected','cookWindows'])
        assert.equal(status[key],0,key);
    assert.equal(status.cookInvalidations,!n && (withdraw||rebind) ? 1 : 0);
    assert.deepEqual([status.cookFrames,status.cookSteps],n ? [0,0] : [2,11]);
    return {...result,live,liveIngots:live.filter(v=>v.items!=='[]').length,cookInvalidations:status.cookInvalidations,
        cookFrames:status.cookFrames,cookSteps:status.cookSteps,clockErrors:status.clockErrors};
}
try{
    const {session,results,save}=lab(root,profile,'probe','furnacepulse');
    assert.deepEqual(results.sha256,hashes);
    for(let i=0;i<2;i++){
        await session(exercise);
        check();
        results.runs[i].saved=audit();
    }
    assert.deepEqual(results.runs[1].live,results.runs[0].live);
    assert.deepEqual(results.runs[1].saved,results.runs[0].saved);
    save();
}finally{
    fs.writeFileSync(privateFile('server.properties'),original);
    assert.deepEqual(fs.readFileSync(privateFile('server.properties')),original);
    assert.deepEqual(fs.readFileSync(privateFile('eula.txt')),agreement);
}

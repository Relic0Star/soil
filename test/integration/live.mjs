// Tick four distant pens in the same Overworld. Probe mode uses a separate
// Forge mod to measure overlap *inside* LivingTickEvent and check section moves.
import {lab,nums} from './lab.mjs';
import assert from 'node:assert/strict';
import {execFileSync} from 'node:child_process';
import {fileURLToPath} from 'node:url';
import path from 'node:path';
const [root,id,mode='probe']=process.argv.slice(2);
assert.ok(['baseline','probe','auto','safe','off','mods','trusted','guard'].includes(mode));
const arg=(name,base)=>Number(process.argv.find(s=>s.startsWith('--'+name+'='))?.split('=')[1]??base);
const count=arg('animals',24), samples=arg('samples',0);
assert.ok(Number.isInteger(count)&&count>=4&&count<=196&&Number.isInteger(samples)&&samples>=0&&samples<=60);
const withProbe=mode==='probe'||mode==='guard';
const parallel=['probe','auto','trusted'].includes(mode);
const {session,save,results}=lab(root,id,mode);
assert.equal(results.mods.includes('regionforgeprobe.jar'),withProbe);
assert.equal(results.mods.length===0,mode==='baseline');
const pens=[[-384,-384],[384,-384],[-384,384],[384,384]];
const expected=4*count;
const p=(x,y,z)=>x+' '+y+' '+z;
const span=(x,z,low,high)=>p(x,low,z)+' '+p(x+31,high,z+31);
const loaded=pens.flatMap(([x,z],i)=>[0,31].map(d=>'execute if loaded '+p(x+d,79,z+d)+' run say RF_PEN_'+i+'_'+d+'_OK'));
const census=['execute store result score animals count if entity @e[tag=rf_live]','scoreboard players get animals count',
    'execute store result score items count if entity @e[tag=rf_item]','scoreboard players get items count'];
const stats=mode==='baseline'?['forge tps']:['regionforge status','forge tps'];
const report=withProbe?['rflive report']:[];
const observe=async ({batch,until,delay,n})=>{
    const check=out=>out.includes('animals has '+expected+' [count]')&&out.includes('items has 32 [count]');
    const snap=async ()=>{
        const out=await batch([...census,...stats,...report]);
        const state=nums(out);
        state.line=out.split(/\r?\n/).find(l=>l.includes('RF_LIVE_RESULT'))?.split('RF_LIVE_RESULT ')[1];
        state.census=check(out);
        return state;
    };
    if(['off','safe'].includes(mode))await batch('regionforge '+mode);
    if(!n)await batch(['scoreboard objectives add count dummy',...pens.map(([x,z])=>'forceload add '+x+' '+z+' '+(x+31)+' '+(z+31))]);
    await until(loaded,out=>(out.match(/RF_PEN_\d+_\d+_OK/g)||[]).length===8);
    if(!n){
        await batch(pens.flatMap(([x,z])=>['fill '+span(x,z,78,84)+' minecraft:stone hollow',
            'fill '+p(x+1,78,z+1)+' '+p(x+30,78,z+30)+' minecraft:grass_block',
            'fill '+p(x+1,84,z+1)+' '+p(x+30,84,z+30)+' minecraft:air']));
        const animals=[],drops=[];
        for(const [x,z] of pens){
            for(let i=0;i<count;i++){
                const species=['cow','pig','sheep','chicken'][i%4];
                const tags=i===0?'"rf_live","rf_cross"':'"rf_live"';
                animals.push('summon '+species+' '+p(x+2.5+2*(i%14),79,z+2.5+2*Math.floor(i/14))+
                    ' {Invulnerable:1b,PersistenceRequired:1b,Tags:['+tags+']}');
            }
            // Eight pairs in each pen. Every pair must merge once. No client
            // may pick up the stacks and all 64 original apples must survive.
            for(let i=0;i<8;i++)for(let j=0;j<2;j++)
                drops.push('summon item '+p(x+2.5+3*i,80,z+29.5)+' {PickupDelay:3000s,Tags:["rf_item"],Item:{id:"minecraft:apple",Count:1b}}');
        }
        const summon=await batch([...animals,...drops]);
        assert.equal((summon.match(/Summoned new /g)||[]).length,expected+64);
    }
    await until(census,check,20000);
    if(withProbe)await batch(['rflive start',...(!n?['rflive cross']:[])]);
    await delay(n?1300:4100);
    const first=await snap();
    console.log('run',n,JSON.stringify(first));
    assert.ok(first.census,'census');
    if(withProbe){
        assert.equal(first.itemCount,64);
        assert.equal(first.drops,32);
        assert.equal(first.animals,expected);
        assert.equal(first.unique,expected);
        assert.equal(first.localCollisions,0);
        assert.equal(first.gaps,0);
        assert.equal(first.duplicates,0);
        assert.equal(first.wrongOwner,0);
        assert.ok(first.minAge>=16);
        assert.equal(first.events,first.elapsed*expected,'exactly one LivingTick per animal per tick');
        if(!n)assert.ok(first.sectionMoves>=4,'real chunk crossing missing');
        if(parallel) {
            assert.ok(first.overlap>=2,first.line);
            assert.match(first.line,/RegionForge-Region-\d+, RegionForge-Region-\d+/);
        }else {
            assert.equal(first.overlap,1);
            assert.match(first.line,/threads=\[Server thread\]/);
        }
    }
    if(parallel){
        assert.ok(first.entityPeak>=2&&first.entityGroups>=4&&first.animalTicks>0,'no concurrent animal work');
        assert.ok(first.itemTicks>0,'no item work');
        assert.equal(first.errors,0);
        assert.equal(first.clockErrors,0);
        if(!n){
            assert.ok(first.mergeSearches>=4&&first.mergeScans>=64,'no independent spatial searches');
            assert.equal(first.mergedItems,32,'item pairs not merged by the independent scheduler');
        }
    }else if(mode!=='baseline')assert.equal(first.animalTicks,0);
    if(withProbe)await batch('rflive stop');
    const times=[];
    if(!n&&samples){
        await delay(5500);
        const now=async()=>Number((await batch('time query gametime')).match(/The time is (\d+)/)?.[1]);
        let last=await now();
        assert.ok(Number.isFinite(last));
        for(let i=0;i<samples;i++){
            let tick=last;
            for(let poll=0;poll<40&&tick-last<105;poll++){
                await delay(Math.max(100,(105-(tick-last))*50));
                tick=await now();
            }
            assert.ok(tick-last>=105);
            const sample=await batch(stats);
            const overall=sample.split(/\r?\n/).find(l=>l.includes('Overall'));
            const ms=Number(overall?.match(/Mean tick time: ([\d.]+)/i)?.[1]);
            assert.ok(ms>0,overall);
            assert.ok(check(await batch(census)),'population changed during measurement');
            times.push({tick,elapsed:tick-last,ms,...nums(sample)});
            last=tick;
            console.log('sample',i,ms);
        }
    }
    if(!n&&parallel){
        for(const [command,enabled] of [['regionforge safe',false],['regionforge off',false],
            ['regionforge auto',true],['team add testguard',false],['team remove testguard',true],
            ['scoreboard objectives add hp health',false],['scoreboard objectives remove hp',true]]){
            const a=nums(await batch([command,'regionforge status']));
            await delay(350);
            const b=await snap();
            assert.equal(b.animalTicks>a.animalTicks,enabled,command);
            const guard=await batch('regionforge status');
            const expected=enabled?'open':command.startsWith('team ')?'scoreboard-teams':command.startsWith('scoreboard ')?'scoreboard-criteria':
                command==='regionforge safe'?'off':'disabled';
            assert.ok(guard.includes('liveGuard='+expected+' ')&&guard.includes('entities='+enabled+' '),command);
            assert.ok(b.census);
        }
    }
    const last=await snap();
    assert.ok(last.census);
    if(withProbe)assert.equal(last.itemCount,64);
    return {first,last,times,expected};
};
await session(observe);
await session(observe);
if(withProbe)assert.ok(results.runs[1].first.minAge>results.runs[0].last.minAge,'drop age did not survive reload');
if(process.argv.includes('--record-cpu')){
    const jdk=process.env.JAVA_HOME?path.join(process.env.JAVA_HOME,'bin',process.platform==='win32'?'java.exe':'java'):'java';
    const tool=fileURLToPath(new URL('../../tools/FlightCheck.java',import.meta.url));
    const file=path.resolve(root,'test-results',results.world+'.jfr');
    results.flight=JSON.parse(execFileSync(jdk,['-Xmx384M',tool,file],{encoding:'utf8',windowsHide:true}));
    console.log('JFR',JSON.stringify(results.flight));
    assert.ok(results.flight.qualified>=2&&results.flight.livingSamples>=10,'Insufficient real entity CPU samples');
}
save();

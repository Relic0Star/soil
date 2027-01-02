// Real random tick selection and Forge Pre/Post hooks, including denied growth.
import assert from 'node:assert/strict';
import {lab,nums} from './lab.mjs';
import {readFrozen as readActivity} from './compat-activity.mjs';
const [root,profile,mode='probe']=process.argv.slice(2);
assert.ok(mode==='probe'||mode==='guard'||mode==='safe');
const {session,save,results}=lab(root,profile,mode,'plants');
assert.ok(results.mods.includes('regionforgeprobe.jar'));
const plots=[[-384,-384,'wheat'],[384,-384,'carrots'],[-384,384,'potatoes'],[384,384,'beetroots']];
const xyz=(...coords)=>coords.join(' ');
const loaded=plots.map(([x,z],i)=>'execute if loaded '+xyz(x,79,z)+' run say RF_PLOT_'+i);
const report=['rfplant report','regionforge status','regionforge regions'];
const activity='regionforge compat activity';
const done=s=>s.includes('plants=768 mature=764 blocked=4 soil=768 dry=4 bad=0');
const inspect=async ({batch,until,n,delay})=>{
    if(mode==='safe')await batch('regionforge safe');
    await batch(['time set noon','weather clear','rfplant load']);
    await until(loaded,s=>plots.every((_,i)=>s.includes('[Server] RF_PLOT_'+i)));
    if(!n){
        const plan=[];
        for(const [x,z,crop] of plots){
            plan.push('fill '+xyz(x+1,77,z+1,x+14,77,z+14)+' stone',
                'fill '+xyz(x+1,78,z+1,x+14,78,z+14)+' farmland[moisture=7]',
                'fill '+xyz(x+1,79,z+1,x+14,79,z+14)+' '+crop,
                'setblock '+xyz(x+2,70,z+2)+' farmland[moisture=0]');
            for(const i of [4,11])for(const j of [4,11]){
                plan.push('setblock '+xyz(x+i,79,z+j)+' air','setblock '+xyz(x+i,78,z+j)+' water');
            }
        }
        await batch(plan);
        await delay(500);
        const initial=await batch('rfplant report');
        assert.match(initial,/plants=768 mature=0 blocked=4 soil=768 dry=0 bad=0/);
        await batch([activity+' start','gamerule randomTickSpeed 2048']);
    }
    await until(report,done,30000);
    const pause='gamerule randomTickSpeed 0';
    await batch(n?pause:[pause,activity+' stop']);
    const out=await batch(report);
    const result={...nums(out),proof:out.split(/\r?\n/).find(l=>l.includes('RF_PLANT_RESULT '))};
    console.log(result.proof);
    assert.ok(done(result.proof));
    assert.equal(result.errors,0);
    if(!n){
        assert.equal(result.post,191*(7+7+7+3),'one Post event per growth stage');
        assert.equal(result.pre,result.post+result.denied);
        assert.ok(result.denied>0);
        if(mode==='probe'){
            assert.ok(result.randomBatches>0&&result.randomPeak>=2&&result.cropTicks>=result.post);
            assert.ok(result.grassTicks>0&&result.soilTicks>0&&result.randomOwnerCalls>0);
            assert.ok(result.overlap>=2);
            assert.match(result.proof,/RegionForge-Region-\d+, RegionForge-Region-\d+/);
        }else {
            assert.equal(result.randomBatches,0);
            assert.equal(result.overlap,1);
            assert.match(result.proof,/threads=\[Server thread\]/);
        }
        const {head,features,operations}=await readActivity(batch);
        assert.equal(head.dropped,0);
        assert.ok(features.every(f=>f.unexpected===0&&f.failures===0));
        const summary=features.find(f=>f.feature==='random');
        // The gamerule is already back at zero. Check the actual routes, not eligibleNow.
        const route=mode==='probe'?'REGION':'OWNER';
        const subjects=operations.filter(o=>o.feature==='random'&&o.operation==='block');
        const crops=plots.map(([,,crop])=>'minecraft:'+crop);
        for(const id of [...crops,'minecraft:farmland']){
            assert.ok(subjects.some(o=>o.subject===id&&o.route===route&&
                (mode!=='guard'||o.reason==='mod-review')),route+' '+id);
        }
        // A sampled crop can skip its Forge event. Every Pre still needs a real tick.
        assert.ok(subjects.filter(o=>crops.includes(o.subject)).reduce((sum,o)=>sum+o.count,0)>=result.pre);
        if(mode!=='probe')assert.equal(summary.region+summary.handoff,0);
        result.activity={head,summary,subjects};
    }else assert.equal(result.pre+result.post,0);
    await batch('rfplant unload');
    return result;
};
await session(inspect);
await session(inspect);
save();

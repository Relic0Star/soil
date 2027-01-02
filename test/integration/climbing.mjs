// A real LivingTick drives both branches of Entity.getBlockJumpFactor.
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import {lab,nums} from './lab.mjs';
import {readFrozen as readActivity} from './compat-activity.mjs';
import {readFrozen} from './handoff-pages.mjs';

const [dir,profile,mode='probe',flag,...extra]=process.argv.slice(2);
assert.ok(['probe','immediate','guard'].includes(mode));
assert.ok(!extra.length&&(flag===undefined||mode==='probe'&&['--side','--side-full'].includes(flag)));
const side=!!flag,full=flag==='--side-full';
const root=path.resolve(dir);
if(side){
    assert.equal(fs.realpathSync(root),root,'Use a direct path to a disposable test server');
    const marker=path.join(root,'.regionforge-test-only');
    assert.ok(fs.lstatSync(marker).isFile());
    assert.equal(fs.readFileSync(marker,'utf8').trim(),'Disposable test server.');
    const props=fs.lstatSync(path.join(root,'server.properties'),{throwIfNoEntry:false});
    assert.ok(!props||props.isFile()&&props.nlink===1);
    const output=fs.lstatSync(path.join(root,'test-results'),{throwIfNoEntry:false});
    assert.ok(!output||output.isDirectory());
}
const {session,save,results}=lab(dir,profile,mode,'climbing');
assert.ok(results.mods.includes('regionforgeprobe.jar'));
if(side){
    // lab() reserves a fresh name. Create only this world's config, never a shared template.
    const world=path.join(root,results.world),config=path.join(world,'serverconfig');
    assert.equal(path.dirname(world),root);
    for(const folder of [world,config]){
        fs.mkdirSync(folder);
        assert.equal(fs.realpathSync(folder),folder);
    }
    fs.writeFileSync(path.join(config,'forge-server.toml'),
        '[server]\nadvertiseDedicatedServerToLan=false\nfullBoundingBoxLadders='+full+'\n',{flag:'wx'});
    results.fullBoundingBoxLadders=full;
}
const cells=[-384,384].flatMap(x=>[-384,384].map(z=>[x,z]));
const offsets=[2,5,8,11];
const trace='regionforge handoffs';

await session(async({batch,until})=>{
    await batch(['regionforge safe',...cells.map(([x,z])=>'forceload add '+x+' '+z)]);
    await until(cells.map(([x,z],i)=>'execute if loaded '+x+' 79 '+z+' run say RF_CLIMB_READY_'+i),
        text=>(text.match(/RF_CLIMB_READY_\d/g)||[]).length===4);
    for(const [x,z] of cells){
        const base=[x,78,z,x+15,78,z+15].join(' ');
        const feet=[x,79,z,x+15,79,z+15].join(' ');
        // The side layout places the center in air and only the east edge across a ladder.
        const screens=side?offsets.map(dx=>'setblock '+[x+dx+1,79,z+4].join(' ')+' regionforgeprobe:climb_screen')
            :['fill '+feet+' regionforgeprobe:climb_screen'];
        const s=await batch(['fill '+base+' regionforgeprobe:jump_pad',...screens,
            ...offsets.map(dx=>'summon cow '+[x+dx+(side ? .8 : .5),79,z+4.5].join(' ')+
                ' {NoAI:1b,Silent:1b,PersistenceRequired:1b,Tags:["rf_climb"]}')]);
        assert.equal((s.match(/Summoned new /g)||[]).length,4);
    }
    const runs=[];
    const rounds=side?[['auto',full?'side-full':'side']]:[
        ['auto','support'],['safe','support'],['off','support'],['auto','support'],['auto','feet']];
    for(const [rule,layout] of rounds) {
        const parallel=mode!=='guard'&&rule==='auto';
        await batch([trace+' start 1024','regionforge compat activity start','regionforge '+rule,
            'rfclimb start'+(layout==='support'?'':' '+layout)]);
        const data=await until('rfclimb report',s=>s.includes('RF_CLIMB_RESULT completed=16 '));
        const line=data.split(/\r?\n/).find(l=>l.startsWith('RF_CLIMB_RESULT '));
        console.log(rule,layout,line);
        assert.ok(line.includes(' layout='+layout.toUpperCase().replace('-','_')+' '));
        const r=nums(line);
        await batch([trace+' stop','regionforge compat activity stop','regionforge safe']);
        assert.equal(r.completed,16);
        assert.equal(r.workerTests,parallel?16:0);
        assert.equal(r.valueErrors,0);
        assert.equal(r.ladders,side&&!full?0:16);
        assert.equal(r.scaffolds,side?0:16);
        assert.equal(r.feet,side?0:16);
        // Even when the non-unit feet factor wins, the support block must still be queried.
        for(const key of ['below','jumps'])assert.equal(r[key],16,key);
        for(const key of ['ladders','scaffolds','feet','below','jumps'])assert.equal(r[key+'Wrong'],0,key);
        const {rows,header}=await readFrozen(batch);
        assert.equal(header.overwritten,0);
        const handoffs={};
        // One Forge helper per cow even when the AABB scan is off and the feet are air.
        for(const [key,expected] of Object.entries({CLIMB_CHECK:16,SCAFFOLD_CHECK:r.scaffolds,
                JUMP_FACTOR:r.feet+r.below,JUMP_EVENT:r.jumps})){
            const matches=rows.filter(row=>row.operation===key);
            assert.equal(matches.length,parallel?expected:0,key);
            assert.ok(matches.every(row=>row.dimension==='minecraft:overworld'&&row.targetThread==='Server thread'));
            handoffs[key]=matches.length;
        }
        if(!parallel)assert.equal(header.total,0);
        const observed=await readActivity(batch);
        assert.equal(observed.head.dropped,0);
        assert.ok(observed.features.every(row=>row.unexpected===0&&row.failures===0));
        const subjects=observed.operations.filter(row=>row.route==='HANDOFF'&&
            ['JUMP_FACTOR','SCAFFOLD_CHECK','JUMP_EVENT'].includes(row.operation));
        const count=(op,id)=>subjects.filter(x=>x.operation===op&&x.subject===id).reduce((a,x)=>a+x.count,0);
        assert.equal(count('JUMP_FACTOR','regionforgeprobe:jump_pad'),parallel?16:0);
        assert.equal(count('JUMP_FACTOR','regionforgeprobe:climb_screen'),parallel&&!side?16:0);
        assert.equal(count('SCAFFOLD_CHECK','regionforgeprobe:climb_screen'),parallel&&!side?16:0);
        assert.equal(count('JUMP_EVENT',''),parallel?16:0,'do not guess the event listener from the inventory');
        runs.push({rule,layout,parallel,expectedVelocity:layout==='feet' ? .315 : .525,...r,handoffs,subjects});
    }
    await batch([trace+' clear','regionforge auto']);
    return {runs};
});
save();

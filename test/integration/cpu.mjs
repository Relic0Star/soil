import assert from 'node:assert/strict';
import {lab,nums} from './lab.mjs';
const [dir,profile,mode='auto']=process.argv.slice(2);
assert.ok(['auto','guard'].includes(mode));
const {session,save}=lab(dir,profile,mode,'cpu');
const roots=[-384,384].flatMap(x=>[-384,384].map(z=>[x,z]));
const ready=roots.map(([x,z])=>'execute if loaded '+x+' 79 '+z+' run say RF_CPU_READY');
await session(async({batch,until,delay})=>{
    await batch('regionforge cpu');
    await batch(roots.map(([x,z])=>'forceload add '+x+' '+z));
    await until(ready,s=>(s.match(/RF_CPU_READY/g)||[]).length===4);
    const setup=[];
    for(const [x,z] of roots){
        setup.push('fill '+[x,78,z,x+15,82,z+15].join(' ')+' stone hollow',
                'fill '+[x+1,82,z+1,x+14,82,z+14].join(' ')+' air');
        for(let i=0;i<100;i++)setup.push('summon cow '+[x+2+i%10*1.25,79,z+2+Math.floor(i/10)*1.25].join(' ')
            +' {Invulnerable:1b,PersistenceRequired:1b,Tags:["rf_cpu"]}');
    }
    assert.equal(((await batch(setup)).match(/Summoned new/g)||[]).length,400);
    const phases=[];
    for(const policy of (mode==='auto'?['auto','safe','off','auto']:['auto'])){
        const start=nums(await batch(['regionforge '+policy,'regionforge status']));
        // The final long window includes the earlier modes. Cover at least
        // a minute, even if the JVM started without any existing history.
        await delay(mode==='auto'&&phases.length===3?42500:7100);
        const out=await batch(['regionforge cpu','regionforge status','execute if entity @e[tag=rf_cpu]']);
        const lines=out.split(/\r?\n/).filter(s=>s.includes('cpu targetSeconds='));
        const windows=lines.map(nums);
        assert.deepEqual(windows.map(w=>w.targetSeconds),[5,60]);
        for(const w of windows){
            assert.ok(w.samples>0&&w.samples<=w.targetSeconds);
            assert.ok(w.elapsedMs>=5000);
            assert.ok(w.jvmCores>0&&w.mainCores>0&&w.mainCores<=1.04);
            for(const role of ['region','clock','dimension','decode'])
                assert.ok(w[role+'Cores']>=0&&w[role+'Cores']<=4.08);
            assert.ok(w.jvmCores+.10>=w.mainCores+w.regionCores+w.clockCores+w.dimensionCores+w.decodeCores);
        }
        const end=nums(out);
        const updates=end.animalTicks-start.animalTicks;
        if(policy==='auto'&&mode==='auto')assert.ok(updates>0&&end.entityPeak>=2);
        else assert.equal(updates,0);
        assert.ok(windows[1].elapsedMs>=windows[0].elapsedMs);
        assert.equal(end.errors+end.decodeErrors+end.clockErrors,0);
        assert.match(out,/count: 400/i);
        assert.match(out,/CPU visible=8 regionLimit=4 /);
        phases.push({policy,updates,workers:end.workers,windows});
        console.log(policy,'animal ticks',updates,lines[0].slice(lines[0].indexOf('cpu target')));
    }
    // Some operating systems charge CPU at coarse intervals. Require a
    // positive reading under sustained load, not on every short sample.
    if(mode==='auto'){
        assert.ok(phases.filter(r=>r.policy==='auto').some(r=>r.windows[0].regionCores>0));
        assert.ok(phases.at(-1).windows[1].elapsedMs>=60000);
    }
    return {phases};
});
save();

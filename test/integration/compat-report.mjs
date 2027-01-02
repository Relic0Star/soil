// Read back the actual command responses. The report must never change policy.
import assert from 'node:assert/strict';
import {lab} from './lab.mjs';

const [dir,profile,mode]=process.argv.slice(2);
const keys=['dimensions','entities','scheduled','random','machines','hoppers','furnaces','campfires'];
const {session,save}=lab(dir,profile,mode,'compatreport');
const cmd='regionforge compat';
const parse=out=>out.split(/\r?\n/).filter(l=>l.includes('{"type":"compat'))
    .map(l=>JSON.parse(l.slice(l.indexOf('{"type":"compat'))));

async function read(batch) {
    const mods=[];
    let first,features,conflicts,page=1;
    do {
        const [head,...rows]=parse(await batch(cmd+' report '+page));
        assert.equal(head?.type,'compat');
        assert.equal(head.schema,1);
        assert.equal(head.page,page);
        assert.equal(head.nextPage,page===head.pages?0:page+1);
        const slice=rows.filter(r=>r.type==='compat_mod');
        assert.ok(slice.length<=8);
        if(!first) {
            first=head;
            features=rows.filter(r=>r.type==='compat_feature');
            conflicts=rows.filter(r=>r.type==='compat_conflict');
            assert.deepEqual(features.map(f=>f.feature),keys);
            assert.deepEqual(features.filter(f=>Object.hasOwn(f,'unpreparedQueueGuard')).map(f=>f.feature),['scheduled']);
            const guard=features.find(f=>f.feature==='scheduled').unpreparedQueueGuard;
            if(mode==='auto')assert.equal(guard,'open');
            if(mode==='guard'||mode==='probe')assert.equal(guard,'non-stock-mod-set');
            assert.equal(conflicts.length,head.conflicts);
        } else assert.equal(slice.length,rows.length,'repeat header rows on later pages');
        assert.equal(head.pages,Math.max(1,Math.ceil(head.entries/8)));
        assert.equal(slice.length,Math.min(8,head.entries-8*(page-1)));
        assert.equal(head.entries,first.entries);
        mods.push(...slice);
        page=head.nextPage;
        assert.ok(!page||page<=Math.ceil(head.entries/8));
    } while(page);
    assert.equal(mods.length,first.entries);
    const names=mods.map(m=>m.id);
    assert.deepEqual(names,[...new Set(names)].sort());
    for(const m of mods) {
        assert.ok(m.version?.length||m.binary==='missing');
        assert.ok(m.blocked.every(k=>keys.includes(k)));
    }
    for(const f of features) {
        const blocked=mods.filter(m=>m.blocked.includes(f.feature)).map(m=>m.id);
        assert.equal(f.blockedCount,blocked.length);
        assert.equal(f.reviewClear,blocked.length===0);
        assert.deepEqual(f.blockedBy,blocked.slice(0,12));
        assert.equal(f.state==='blocked',f.reasons.length>0);
        assert.deepEqual(f.limitations,conflicts.filter(c=>c.affected===f.feature).map(c=>c.hook));
        assert.equal(f.state,f.reasons.length?'blocked':f.limitations.length?'limited':'eligible');
        if(blocked.length)assert.ok(f.reasons.includes('mod-review'));
    }
    return {head:first,features,mods,conflicts};
}

await session(async({batch})=>{
    const original=await batch(cmd);
    assert.equal((original.match(/feature=\w+ blockedBy=/g)||[]).length,8);
    // lab.mjs disables random ticks to keep the test world deterministic.
    if(mode==='auto'||mode==='probe'){
        const zero=await read(batch);
        assert.equal(zero.head.randomTickSpeed,0);
        const random=zero.features.find(row=>row.feature==='random');
        assert.equal(random.state,'blocked');
        assert.deepEqual(random.reasons,['randomTickSpeed=0']);
        assert.ok(zero.features.filter(row=>row.feature!=='random'&&!(mode==='probe'&&['machines','hoppers'].includes(row.feature)))
            .every(row=>row.state==='eligible'));
    }
    await batch('gamerule randomTickSpeed 3');
    const first=await read(batch);
    const {head,features,mods}=first;
    const ids=mods.map(m=>m.id);
    assert.equal(head.mode,'auto');
    assert.equal(head.randomTickSpeed,3);
    assert.equal(head.vanillaEligibleAtStartup,mode==='auto');
    assert.ok(!Object.hasOwn(head,'vanillaOptimizations'));
    assert.equal(head.dimension,'minecraft:overworld');
    assert.ok((await batch(cmd+' report 2147483647')).includes('page out of range'));
    assert.equal(head.profile,mode==='utility'?'utility':mode==='utility-extra'?'mismatch':'strict');
    const f=k=>features.find(row=>row.feature===k);
    const details=await batch(cmd+' detail');
    assert.equal((details.match(/feature=\w+ state=/g)||[]).length,8);
    const guards=out=>[...out.matchAll(/ unpreparedQueueGuard=(\S+)/g)].map(m=>m[1]);
    const guard=f('scheduled').unpreparedQueueGuard;
    assert.deepEqual(guards(details),[guard]);
    assert.ok(details.split(/\r?\n/).some(l=>l.includes('feature=scheduled state=')&&guards(l).length));
    for(const k of keys) {
        const text=await batch(cmd+' explain '+k);
        assert.ok(text.includes('feature='+k+' state='+f(k).state));
        assert.deepEqual(guards(text),k==='scheduled'?[guard]:[]);
        assert.equal((text.match(/feature=\w+ state=/g)||[]).length,1);
        assert.deepEqual([...text.matchAll(/\bmod=([\w]+) version=/g)].map(m=>m[1]),f(k).blockedBy.slice(0,8));
    }
    assert.ok((await batch(cmd+' conflicts')).includes('compat conflicts='+head.conflicts));
    if(mode==='auto'||mode==='probe'){
        assert.equal(head.conflicts,0);
        assert.ok(features.filter(row=>mode==='auto'||!['machines','hoppers'].includes(row.feature)).every(row=>row.state==='eligible'));
        if(mode==='auto') assert.deepEqual(ids,[]);
        else {
            assert.deepEqual(ids,['regionforgeprobe']);
            assert.equal(mods[0].legacyTrusted,true);
            assert.equal(f('machines').reviewClear,true);
            assert.equal(f('machines').state,'blocked');
            assert.deepEqual(f('machines').reasons,['forge-ticker-owner']);
            assert.equal(f('hoppers').reviewClear,true);
            assert.equal(f('hoppers').state,'blocked');
            assert.deepEqual(f('hoppers').reasons,['forge-inventory-owner']);
        }
        await batch('team add compatibility_probe');
        const guarded=await read(batch);
        for(const row of guarded.features.filter(row=>['entities','scheduled','random','hoppers'].includes(row.feature)))
            assert.ok(row.reasons.includes('scoreboard-teams'));
        assert.equal(guarded.features.find(row=>row.feature==='machines').state,mode==='probe'?'blocked':'eligible');
        for(const k of ['furnaces','campfires'])
            assert.equal(guarded.features.find(row=>row.feature===k).state,'eligible');
        await batch('team remove compatibility_probe');
    } else if(mode==='drop-conflict'){
        assert.deepEqual(first.conflicts.map(c=>[c.hook,c.affected,c.fallback]),[['drop','entities','owner-items']]);
        assert.equal(f('entities').state,'limited');
        assert.ok(features.filter(r=>r.feature!=='entities').every(r=>r.state==='blocked'));
    } else if(['read-control','read-supplier','read-storage'].includes(mode)){
        const hook=mode==='read-control'?[]:[mode==='read-storage'?'read-storage':'read-worker'];
        assert.deepEqual(first.conflicts.map(c=>c.hook),hook);
        assert.ok(first.conflicts.every(c=>c.affected==='chunk-reads'&&c.fallback==='original-read'));
        assert.equal(head.parallelReads,mode==='read-control');
        assert.ok(features.every(r=>r.state==='blocked'));
    } else if(mode==='scoped'){
        assert.deepEqual(mods[0].reviewed,['campfires']);
        assert.equal(f('campfires').state,'eligible');
        assert.equal(f('furnaces').state,'blocked');
    } else if(mode==='utility'){
        assert.ok(mods.every(m=>m.binary==='match'));
        assert.deepEqual(features.filter(row=>row.state==='eligible').map(row=>row.feature),['furnaces','campfires']);
    } else if(mode==='utility-extra'){
        assert.equal(mods.find(m=>m.id==='jade')?.binary,'extra');
        assert.ok(features.every(row=>!row.reviewClear));
    } else if(['guard','utility-strict','mods','create'].includes(mode)){
        assert.ok(mods.length&&features.every(row=>!row.reviewClear));
        assert.ok(mods.every(m=>m.binary==='unchecked'));
        if(mode==='create'){
            assert.ok(ids.includes('create')&&head.pages>1);
            const second=await batch(cmd+' explain entities 2');
            assert.deepEqual([...second.matchAll(/\bmod=([\w]+) version=/g)].map(m=>m[1]),ids.slice(8,16));
        }
        if(mode==='mods'||mode==='create') for(const id of ['farmersdelight','waystones','balm'])assert.ok(ids.includes(id));
    } else throw Error('Unknown fixture mode '+mode);
    for(const rule of ['safe','off']){
        await batch('regionforge '+rule);
        const view=await read(batch);
        assert.equal(view.head.mode,rule);
        assert.equal(view.head.vanillaEligibleAtStartup,head.vanillaEligibleAtStartup);
        if(rule==='off')assert.equal(view.head.parallelReads,false);
        assert.ok(view.features.every(r=>r.reasons.includes('mode-'+rule)));
        assert.deepEqual(view.mods,mods);
    }
    await batch('regionforge auto');
    const again=await read(batch);
    assert.deepEqual(again.features,features);
    assert.deepEqual(again.mods,mods);
    assert.ok((await batch(cmd)).includes('compatProfile='+head.profile+' '));
    await batch('gamerule randomTickSpeed 0');
    return first;
});
save();

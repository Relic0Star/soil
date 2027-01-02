// Verify command output across startup policies on marked v2-main and v2-api fixtures.
import fs from 'node:fs';
import path from 'node:path';
import assert from 'node:assert/strict';
import {lab} from './lab.mjs';
import {replaceTestPolicy,restoreTestPolicy,preflight} from './test-policy.mjs';
const [base,prefix,...extra]=process.argv.slice(2);
assert.ok(base&&prefix&&!extra.length,'node test/integration/compat-controls.mjs <workspace> <new prefix>');
assert.match(prefix,/^[a-z0-9-]{1,30}$/);
const core='regionforge-1.20.1-0.5.9.jar',probe='regionforgeprobe.jar';
for(const [name,expected] of [['v2-main',[core]],['v2-api',[core,probe]]]){
    const home=path.resolve(base,name),mods=path.join(home,'mods');
    assert.equal(fs.realpathSync(home),home);
    preflight(home);
    assert.equal(fs.readFileSync(path.join(home,'.regionforge-test-only'),'utf8').trim(),'Disposable test server.');
    assert.match(fs.readFileSync(path.join(home,'eula.txt'),'utf8'),/^eula=true\s*$/mi);
    assert.ok(fs.lstatSync(mods).isDirectory());
    assert.deepEqual(fs.readdirSync(mods).sort(),expected);
    for(const n of expected){
        const file=path.join(mods,n);
        assert.ok(fs.lstatSync(file).isFile());
        assert.ok(fs.readFileSync(file).equals(fs.readFileSync(new URL('../../build/'+n,import.meta.url))),n);
    }
}
const smoke=['regionforge health','regionforge cpu','regionforge regions','regionforge status','regionforge prepare status','regionforge compat'];
const tests=[
    ['single','v2-main',['workers=1','compatibility-profile=utility']],
    ['missing','v2-api',['workers=4','compatibility-profile=utility']],
    ['requires','v2-api',['workers=4','reviewed-mods.hoppers=regionforgeprobe']],
    ['settings','v2-main',['workers=4','machine-ticks=false','independent-tasks=false','scheduled-ticks=false','entity-ticks=false','parallel-random-ticks=false','parallel-dimensions=off']],
    ['disabled','v2-main',['workers=4','enabled=false']],
    ['criteria','v2-main',['workers=4']],
];
const parse=out=>out.split(/\r?\n/).filter(l=>l.includes('{"type":"compat')).map(l=>JSON.parse(l.slice(l.indexOf('{"type":"compat'))));
for(const [name,fixture,lines] of tests){
    const home=path.join(base,fixture);
    const config=path.join(home,'config','regionforge.properties');
    const initial=fs.existsSync(config)?fs.readFileSync(config):null;
    preflight(home);
    replaceTestPolicy(home,lines);
    try{
        const {session,save}=lab(home,prefix+'-'+name,name,'diagcontrol');
        await session(async({batch,until})=>{
            await batch('gamerule randomTickSpeed 3');
            const status=await batch(smoke);
            for(const s of ['health window=100 ','health window=1200 ','CPU visible=8 regionLimit=','Live regions (last 60s','prepare waiting=0 loading=0','compatProfile=','liveGuard='])
                assert.ok(status.includes(s),s);
            const reports=[];
            const report=async(phase,where='')=>{
                const [head,...rows]=parse(await batch(where+'regionforge compat report 1'));
                assert.ok(head,phase);
                assert.deepEqual([head.type,head.schema,head.page,head.pages,head.nextPage,head.conflicts],
                    ['compat',1,1,1,0,0]);
                const features=rows.filter(r=>r.type==='compat_feature');
                const mods=rows.filter(r=>r.type==='compat_mod');
                assert.deepEqual(features.map(r=>r.feature),
                    ['dimensions','entities','scheduled','random','machines','hoppers','furnaces','campfires']);
                assert.deepEqual(features.filter(r=>Object.hasOwn(r,'unpreparedQueueGuard')).map(r=>r.feature),['scheduled']);
                assert.equal(mods.length,head.entries);
                assert.equal(rows.length,features.length+mods.length);
                const view={head,features:Object.fromEntries(features.map(r=>[r.feature,r])),mods};
                reports.push({phase,...view});
                return view;
            };
            const view=await report('initial');
            const {head,features,mods}=view;
            const expectedGuard={single:'open',missing:'non-stock-mod-set',requires:'non-stock-mod-set',
                settings:'scheduled-ticks=false',disabled:'enabled=false',criteria:'open'};
            assert.equal(features.scheduled.unpreparedQueueGuard,expectedGuard[name],name);
            const check=(k,cause)=>assert.ok(features[k].reasons.includes(cause),k+' '+cause+' '+JSON.stringify(features[k]));
            assert.equal(head.mode,'auto');
            assert.equal(head.dimension,'minecraft:overworld');
            const nether=await report('nether','execute in minecraft:the_nether run ');
            assert.deepEqual(nether,{...view,head:{...head,dimension:'minecraft:the_nether'}});
            if(name==='single'||name==='missing'){
                assert.equal(head.profile,'mismatch');
                const absent=mods.filter(m=>m.binary==='missing');
                assert.deepEqual(absent.map(m=>m.id),['clumps','ferritecore','mixinextras','modernfix']);
                assert.ok(absent.every(m=>m.version===''&&!m.blocked.length));
                if(name==='missing'){
                    assert.equal(mods.find(m=>m.id==='regionforgeprobe').binary,'extra');
                    assert.ok(Object.values(features).every(r=>!r.reviewClear&&r.blockedCount===1));
                }else{
                    assert.equal(head.liveGuard,'single-worker');
                    assert.match(status,/\bregions=false workers=1\b/);
                    assert.match(status,/\bliveGuard=single-worker scheduledCallbacks=false\b/);
                    for(const [key,feature] of Object.entries(features))if(key!=='dimensions'){
                        assert.equal(feature.state,'blocked',key);
                        assert.deepEqual(feature.reasons,['single-worker'],key);
                    }
                    for(const command of ['detail','explain scheduled']){
                        const lines=(await batch('regionforge compat '+command)).split(/\r?\n/)
                            .filter(line=>line.includes(' unpreparedQueueGuard='));
                        assert.equal(lines.length,1);
                        assert.match(lines[0],/\bfeature=scheduled state=blocked\b/);
                        assert.deepEqual([...lines[0].matchAll(/ unpreparedQueueGuard=(\S+)/g)].map(m=>m[1]),['open']);
                    }
                }
            }else if(name==='requires'){
                assert.equal(features.hoppers.reviewClear,true);
                assert.equal(features.hoppers.state,'blocked');
                assert.equal(features.machines.reviewClear,false);
                check('hoppers','requires-machines');
                check('machines','mod-review');
            }else if(name==='disabled'){
                assert.equal(head.liveGuard,'disabled');
                for(const k of Object.keys(features))check(k,'enabled=false');
            }else if(name==='settings'){
                assert.equal(head.liveGuard,'off');
                assert.match(status,/\bliveGuard=off\b/);
                assert.ok(Object.values(features).every(r=>r.reviewClear&&r.state==='blocked'));
                check('dimensions','parallel-dimensions=off');
                check('entities','entity-ticks=false');
                check('scheduled','scheduled-ticks=false');
                check('random','parallel-random-ticks=false');
                for(const k of ['machines','hoppers','furnaces','campfires'])check(k,'machine-ticks=false');
                for(const k of ['furnaces','campfires'])check(k,'independent-tasks=false');
            }else{
                assert.ok(Object.values(features).every(r=>r.state==='eligible'));
                assert.match(await batch('scoreboard objectives add rf_dummy dummy'),/Created new objective \[rf_dummy\]/);
                assert.deepEqual(await report('dummy'),view);
                assert.match(await batch('scoreboard objectives add rf_observed totalKillCount'),
                    /Created new objective \[rf_observed\]/);
                // The dimension decision is from the last tick. Wait for it to agree with the live guard.
                await until('regionforge status',s=>/\bdimensions=scoreboard-criteria\b/.test(s)&&
                    /\bliveGuard=scoreboard-criteria\b/.test(s));
                const limited=await report('observed');
                assert.deepEqual(limited.head,{...head,dimensionGuard:'scoreboard-criteria',liveGuard:'scoreboard-criteria'});
                assert.deepEqual(limited.mods,mods);
                for(const k of ['dimensions','entities','scheduled','random','hoppers'])
                    assert.deepEqual(limited.features[k],{...features[k],state:'blocked',reasons:['scoreboard-criteria']});
                for(const k of ['machines','furnaces','campfires'])assert.deepEqual(limited.features[k],features[k]);
                assert.match(await batch('scoreboard objectives remove rf_observed'),/Removed objective \[rf_observed\]/);
                await until('regionforge status',s=>/\bdimensions=parallel\b/.test(s)&&/\bliveGuard=open\b/.test(s));
                assert.deepEqual(await report('restored'),view);
            }
            return {name,commands:smoke,nether:nether.head.dimension,...view,reports};
        });
        save();
    }finally{
        restoreTestPolicy(home);
        assert.deepEqual(fs.existsSync(config)?fs.readFileSync(config):null,initial);
    }
}

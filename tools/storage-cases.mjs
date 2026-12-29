// Offline checks independent of the live test assertions. The digest comes
// from the unmodified Forge run, including unused entries and wide palettes.
import assert from 'node:assert/strict';

const only=(o,names)=>assert.deepEqual(Object.keys(o).sort(),names.split(' ').sort());
const count=n=>assert.ok(Number.isSafeInteger(n)&&n>=0);
const policy={packing:'uniform-section-writes',arrivals:'arrival-holds','tick-index':'random-tick-index',autosave:'paced-autosave'};
const packed='2cb1abe687c853edef055af51b7067b14b903acea64af306a06e248c54a0eed1';

function arrivals(r,active){
    const [a,b]=r.runs;
    only(a,'first safe prepared next end off stopping');only(b,'fresh');
    const expect=(round,live)=>{
        const bursts=active?round:0,held=active&&live?4:0;
        return {candidates:0,held,limit:16,holdTicks:60,bursts,accepted:bursts*4,released:bursts*4-held,failed:0,releaseErrors:0};
    };
    for(const [field,round,held] of [['first',1,true],['safe',1,false],['prepared',1,false],
        ['next',2,true],['end',2,false],['off',3,false],['stopping',4,true]])
        assert.deepEqual(a[field],expect(round,held));
    assert.deepEqual(b.fresh,expect(0,false));
}

function index(row,active){
    only(row,'restart updates indexPages indexHits indexMisses indexProbes mismatches indexBlocks indexFluids indexEdits indexMarks');
    const {restart,updates,...counters}=row;
    assert.equal(updates,24);
    for(const n of Object.values(counters))count(n);
    assert.equal(row.mismatches,0);
    if(!active){assert.ok(Object.values(counters).every(n=>n===0));return}
    assert.ok(row.indexPages>=4&&row.indexHits>5000&&row.indexMisses>0);
    assert.equal(row.indexProbes,256+Math.floor(row.indexHits/1024));
    assert.ok(row.indexBlocks>=24&&row.indexFluids>=3);
    assert.ok(row.indexEdits>=row.indexMarks&&row.indexMarks>0&&row.indexMarks<=64*row.indexPages);
}

function pacing(row,active,n){
    only(row,'restart paused verified frame after disk');
    assert.equal(row.verified,64);
    assert.equal(row.paused,n===1);
    assert.deepEqual(row.disk,{blocks:64,emeralds:n+5});
    for(const x of [row.frame,row.after]){
        only(x,'saveTick saveScans saveChecks saveWrites savePending savePeak saveExpired saveYields saveErrors '+
            'middleScans middleWrites lateWrites steadyPeak');
        for(const v of Object.values(x))count(v);
        assert.ok(x.saveTick>=470&&x.saveTick<1650);
        assert.equal(x.saveErrors+x.saveExpired+x.middleScans+x.middleWrites+x.lateWrites+x.steadyPeak,0);
        assert.ok(x.saveChecks<=48*(x.saveTick-399)&&x.savePeak<=3&&x.saveWrites<=x.saveChecks);
        if(active&&!n){
            assert.equal(x.saveScans,1);
            assert.ok(x.savePeak>0&&x.saveWrites>=x.savePeak);
        }else {
            const {saveTick,...zero}=x;
            assert.ok(Object.values(zero).every(v=>v===0));
        }
    }
    for(const k of ['saveTick','saveWrites','saveChecks','saveYields','savePeak'])assert.ok(row.after[k]>=row.frame[k]);
    assert.equal(row.frame.saveChecks+row.frame.savePending,row.after.saveChecks+row.after.savePending);
}

export function checkStorageCase(type,mode,r){
    assert.ok(Object.hasOwn(policy,type));
    const baseline=mode==='baseline',active=mode==='auto';
    assert.equal(r.mode,mode);
    const split=mode==='uniform'||mode==='mixed';
    assert.ok(['guard','disabled','auto'].includes(mode)||((split||baseline)&&type==='packing'));
    only(r,'mode world profile mods sha256 runs'+(Object.hasOwn(r,'policy')?' policy':''));
    const jars=baseline?[]:['regionforge-1.20.1-0.5.9.jar'];
    if(mode==='guard')jars.push('regionforgeprobe.jar');
    assert.deepEqual(r.mods,jars);
    assert.deepEqual(Object.keys(r.sha256).sort(),[...jars].sort());
    for(const hash of Object.values(r.sha256))assert.match(hash,/^[a-f0-9]{64}$/);
    const suffix={baseline:'-base',disabled:'-off',guard:'-guard',auto:'',uniform:'-uniform',mixed:'-mixed'}[mode];
    assert.ok(r.profile.endsWith('-'+type+suffix));
    assert.equal(r.world,'rf-'+(type==='tick-index'?'tickindex':type)+'-'+r.profile);
    assert.equal(r.runs.length,2);
    if(r.policy!==undefined)assert.ok(Array.isArray(r.policy)&&r.policy.every(v=>typeof v==='string'));
    const uniform=active||mode==='uniform',encode=active||mode==='mixed';
    const checkSetting=(name,value)=>{
        const key=name+'=';
        const settings=(r.policy??[]).filter(v=>v.startsWith(key));
        if(mode==='disabled'||split||settings.length)assert.deepEqual(settings,[key+value]);
    };
    checkSetting(policy[type],mode!=='disabled'&&(type!=='packing'||mode!=='mixed'));
    if(type==='packing')checkSetting('mixed-section-writes',mode!=='disabled'&&mode!=='uniform');
    if(type==='arrivals'){arrivals(r,active);return}
    for(const [n,row] of r.runs.entries()){
        assert.equal(row.restart,n===1);
        if(type==='autosave')pacing(row,active,n);
        if(type==='tick-index')index(row,active);
        if(type==='packing'){
            only(row,baseline?'restart verified disk':'restart verified counters disk');
            assert.equal(row.verified,348);
            assert.deepEqual(row.disk,{sections:96,sha256:packed});
            if(!baseline){
                only(row.counters,'uniform mixed converted compacted');
                const c=row.counters;
                for(const n of Object.values(c))count(n);
                if(uniform)assert.ok(c.uniform>0&&c.mixed>=12);
                else assert.equal(c.uniform+c.mixed,0);
                if(encode)assert.ok(c.converted>=12&&c.compacted>=8);
                else assert.equal(c.converted+c.compacted,0);
            }
        }
    }
}

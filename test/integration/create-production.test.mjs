// Offline checks for the evidence produced by two real Create server boots.
import assert from 'node:assert/strict';
import {test} from 'node:test';
import {compare,verifyAudit} from './create-production.mjs';
import {core} from './forge-logistics.mjs';
import {expectedMods} from './forge-matrix.mjs';

function audit(paused) {
    return {stage:paused?'paused':'finished',chunks:8,lines:[0,1,2,3].map(id=>({
        id,motor:16,cog:paused?null:16,mill:paused?0:-16,
        source:[],feed:[],input:paused?[{Slot:0,id:'minecraft:cobblestone',Count:1,tag:{lane:id}}]:[],
        output:[],drain:[],sink:[{Slot:0,id:'minecraft:gravel',Count:paused?1:2}]
    }))};
}

test('each line retains one original input at pause and ships exactly two gravel at completion',()=>{
    for(const paused of [true,false]) {
        const proof=audit(paused);
        verifyAudit(proof,proof.stage);
        for(const mutate of [
            l=>l.sink[0].Count++,l=>l.sink[0].Slot++,l=>l.sink[0].id='minecraft:cobblestone',
            l=>l.sink.push(l.sink[0]),l=>l.feed.push(l.sink[0]),l=>l.source.push(l.sink[0]),
            l=>l.output.push(l.sink[0]),l=>l.drain.push(l.sink[0]),l=>l.motor=0,
            l=>l.cog=paused?16:null,l=>l.mill=paused?-16:0,l=>l.id=1,
            l=>paused?l.input[0].tag.lane++:l.input.push(l.sink[0])
        ]) {
            const copy=structuredClone(proof);
            mutate(copy.lines[0]);
            assert.throws(()=>verifyAudit(copy,proof.stage));
        }
    }
});

function report(strict) {
    const sha256=Object.fromEntries(expectedMods('v2-create').map(m=>[m.filename,'a'.repeat(64)]));
    if(strict)sha256[core]='b'.repeat(64);
    const blockedBy='balm clumps create farmersdelight ferritecore flywheel jade kuma_api mixinextras modernfix ponder waystones'.split(' ');
    const policy='dimensions entities scheduled random machines hoppers furnaces campfires'.split(' ')
        .map(feature=>({feature,blockedBy,state:'blocked',reviewClear:false,blockedCount:12,reasons:['mod-review']}));
    return {mode:strict?'strict':'baseline',sha256,runs:[true,false].map(paused=>({
        audit:audit(paused),reloadedChunks:paused?8:0,pausedTicks:41,
        pausedTimers:strict?[159,162,158,164]:[166,165,164,167],
        resume:paused?null:{ticks:23,timers:strict?[137,140,135,141]:[143,143,142,144]},
        policy:strict?policy:null,counters:strict?{errors:0,hopperTransfers:0,joinedMachineTicks:0}:null
    }))};
}

test('A/B requires the same pack, strict owner guards, chunk reload and persisted partial progress',()=>{
    compare(report(false),report(true));
    for(const mutate of [
        r=>r.mode='scoped',r=>delete r.sha256[core],r=>r.sha256[Object.keys(r.sha256)[0]]='c'.repeat(64),
        r=>r.runs.pop(),r=>r.runs.reverse(),r=>r.runs[0].reloadedChunks--,r=>r.runs[1].pausedTicks=39,
        r=>r.runs[0].pausedTimers[0]=0,r=>r.runs[1].pausedTimers[1]++,r=>r.runs[0].pausedTimers.pop(),
        r=>r.runs.forEach(s=>s.pausedTimers[0]=250),r=>r.runs[1].counters.errors++,
        r=>r.runs[0].counters.hopperTransfers++,r=>r.runs[0].counters.joinedMachineTicks++,
        r=>r.runs[1].policy[0].blockedBy.pop(),r=>r.runs[1].policy[0].reviewClear=true
    ]) {
        const strict=report(true);
        mutate(strict);
        assert.throws(()=>compare(report(false),strict));
    }
});

test('reconnecting must continue the partial grind at one timer unit per powered game tick',()=>{
    for(const mutate of [
        s=>s.resume=null,s=>s.resume.ticks=0,s=>s.resume.ticks=55,
        s=>s.resume.timers.pop(),s=>s.resume.timers[0]=0,
        s=>s.resume.timers[0]=250-s.resume.ticks,
        s=>s.resume.timers[0]=s.pausedTimers[0],
        s=>s.resume.timers[0]=s.pausedTimers[0]-2*s.resume.ticks
    ]) {
        const base=report(false);
        mutate(base.runs[1]);
        assert.throws(()=>compare(base,report(true)));
    }
});

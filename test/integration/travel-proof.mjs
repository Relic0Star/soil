// Only numeric measurements and fixed labels go into the public report.
// Client identities, server paths, log output and absolute cursors stay private.
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import {createHash} from 'node:crypto';
import {verifyHealth,verifySpan} from './tick-health.mjs';

export const columns=['endTick','samples','tps','intervalMs','workMs','workP95','workMax',
    'intervalMax','over50','over100','jvmCores','mainCores','regionCores','intervalP95'];
const keys=(o,names)=>assert.deepEqual(Object.keys(o).sort(),names.split(' ').sort());
const uint=(n,min=0,max=Number.MAX_SAFE_INTEGER)=>assert.ok(Number.isSafeInteger(n)&&n>=min&&n<=max);
const number=(n,min=0,max=Infinity)=>assert.ok(Number.isFinite(n)&&n>=min&&n<=max);
const round=x=>Math.round(x*1000)/1000;
const sum=(rows,k)=>rows.reduce((total,row)=>total+row[k],0);
const max=(rows,k)=>Math.max(...rows.map(row=>row[k]));
const digest=x=>createHash('sha256').update(x).digest('hex');
function totals(rows){
    const ticks=sum(rows,1);
    const durationMs=round(rows.reduce((s,row)=>s+row[1]*row[3],0));
    const mspt=round(rows.reduce((s,row)=>s+row[1]*row[4],0)/ticks);
    return {ticks,durationMs,mspt,minTps:Math.min(...rows.map(v=>v[2])),
        highestP95:max(rows,5),maxWork:max(rows,6),maxInterval:max(rows,7),
        over50:sum(rows,8),over100:sum(rows,9),
        jvmCores:round(sum(rows,10)/rows.length),mainCores:round(sum(rows,11)/rows.length),
        regionCores:round(sum(rows,12)/rows.length)};
}
function stages(route,exact){
    const names=route==='prepare'?['ready','arrived','settled','released']:['arrived','settled'];
    if(exact)names.push('steady');
    return names;
}
export function validate(t){
    keys(t,'players mode route windows layout receipt core audit positions steps entityPeak hopperPeak transfers '+
        'buffered spreadMs flushMs stopMs stages firstTick coverage intervals summary');
    const {players,mode,route,windows,layout,audit,intervals}=t;
    for(const value of [t.receipt,t.core])assert.match(value,/^[a-f0-9]{64}$/);
    assert.ok(['auto','off'].includes(mode)&&['prepare','cold'].includes(route));
    assert.ok(route!=='prepare'||mode==='auto');
    assert.ok(['chests','barrels','soak'].includes(layout));
    uint(players,4,60);
    assert.equal(players%4,0);
    uint(windows,4,layout==='soak'?120:20);
    assert.equal(t.positions,players*windows);
    assert.equal(t.steps,t.positions*40);
    keys(audit,'files cows chains items');
    uint(audit.files,1);
    assert.equal(audit.cows,players*6);
    assert.equal(audit.chains,players*(layout==='chests'?1:2));
    assert.equal(audit.items,audit.chains*(layout==='soak'?1728:320));
    uint(t.entityPeak,0,8);
    uint(t.hopperPeak,0,8);
    uint(t.transfers);
    uint(t.buffered);
    if(mode==='off'){
        assert.equal(t.entityPeak+t.hopperPeak+t.transfers+t.buffered,0);
    } else {
        assert.ok(t.entityPeak>0);
        if(layout!=='chests'&&audit.chains>=96)assert.ok(t.hopperPeak>1&&t.transfers>0&&t.buffered>0);
    }
    for(const k of ['spreadMs','flushMs','stopMs'])uint(t[k],1);
    assert.ok(['continuous','rolling100'].includes(t.coverage));
    const exact=t.coverage==='continuous';
    if(layout==='soak')assert.ok(exact);
    const expected=stages(route,exact);
    assert.deepEqual(t.stages.map(s=>s.name),expected);
    let last;
    for(const s of t.stages){
        keys(s,'name ticks fromTick toTick elapsedMs intervalMax workMax over100');
        uint(s.ticks,1,1200);
        uint(s.fromTick);
        uint(s.toTick,s.fromTick+1);
        assert.equal(s.toTick-s.fromTick,s.ticks);
        if(last!==undefined)assert.equal(s.fromTick,last);
        last=s.toTick;
        uint(s.elapsedMs,1);
        number(s.intervalMax,0.01);
        number(s.workMax,0,s.intervalMax);
        uint(s.over100,0,s.ticks);
        if(s.intervalMax!==100)assert.equal(s.over100>0,s.intervalMax>100);
    }
    assert.equal(t.firstTick,exact?last:0);
    let previous=t.firstTick;
    assert.equal(intervals.length,windows);
    for(const row of intervals){
        assert.ok(Array.isArray(row)&&row.length===columns.length);
        const [end,n,tps,interval,work,p95,workMax,peak,over50,over100,jvm,main,region,intervalP95]=row;
        uint(n,100,1200);
        uint(end,previous+n);
        if(exact)assert.equal(end,previous+n);
        else {assert.equal(n,100);assert.ok(end-previous>=105)}
        previous=end;
        number(tps,.01,20);
        number(interval,.01);
        assert.ok(Math.abs(tps-Math.min(20,1000/interval))<.012);
        number(work,0,interval);
        number(p95,.01,workMax);
        number(intervalP95,p95,peak);
        number(workMax,work,peak);
        number(peak,interval);
        uint(over50,0,n);
        uint(over100,0,n);
        if(workMax!==50)assert.equal(over50>0,workMax>50);
        if(peak!==100)assert.equal(over100>0,peak>100);
        number(jvm,0,20);number(main,0,1.1);number(region,0,8.1);
        if(mode==='off')assert.equal(region,0);
    }
    assert.deepEqual(t.summary,totals(intervals));
    return t;
}
export function summarize(r,audit,receipt){
    assert.equal(r.exitCode,0);
    assert.equal(r.saved,true);
    assert.equal(r.failed,undefined);
    assert.equal(r.logErrors,0);
    assert.deepEqual(r.errors,[]);
    assert.deepEqual(r.phases.map(x=>x.stage),['boot','login','spread','farm']);
    for(const p of r.phases){
        assert.equal(p.players,p.stage==='boot'?0:r.count);
        assert.equal(p.errors,0);
        verifyHealth(p.tick);
    }
    assert.equal(r.loginMs.length,r.count/4);
    for(const ms of r.loginMs)uint(ms,1);
    const {farm,timeline,positions,steps,spreadMs,flushMs,travel:route}=r.stats;
    if(r.route!==undefined)assert.equal(r.route,route);
    uint(r.stats.keepMin,1);
    uint(r.stats.chunksMin,1);
    assert.equal(farm.areas,r.count/4);
    assert.equal(farm.hoppers,audit.chains);
    assert.equal(farm.cows,audit.cows);
    assert.equal(farm.itemsBefore,audit.items);
    assert.equal(farm.itemsAfter,audit.items);
    assert.equal(farm.transferred.length,audit.chains);
    for(const count of farm.transferred)uint(count,1,audit.items/audit.chains);
    // Early short trials predate the layout field. The first long trial
    // described the container type only. Verify the actual per-chain supply.
    const layout=audit.items===1728*audit.chains?'soak':audit.chains===r.count?'chests':'barrels';
    if(layout==='soak')assert.ok(['barrels','soak'].includes(r.stats.layout));
    else assert.equal(r.stats.layout??'chests',layout);
    const exact=r.rows[0].span!==undefined,phases=stages(route,exact);
    const names=['start',...phases];
    if(exact)for(let i=1;i<=r.windows;i++)names.push('span-'+i);
    assert.deepEqual(timeline.map(v=>v.tag),names);
    assert.equal(timeline[0].span,null);
    let lastCursor;
    for(let i=1;i<timeline.length;i++){
        const entry=timeline[i],span=verifySpan(entry.span);
        assert.equal(entry.game-timeline[i-1].game,span.samples);
        assert.ok(entry.ms>timeline[i-1].ms);
        if(lastCursor!==undefined)assert.equal(span.cursor,lastCursor+span.samples);
        lastCursor=span.cursor;
    }
    const marks=phases.map((name,i)=>{
        const from=timeline[i],to=timeline[i+1],span=to.span;
        return {name,ticks:span.samples,fromTick:from.game,toTick:to.game,elapsedMs:to.ms-from.ms,
            intervalMax:span.intervalMax,workMax:span.workMax,over100:span.intervalOver100};
    });
    const firstTick=exact?marks.at(-1).toTick:0;
    let end=firstTick;
    const intervals=r.rows.map((row,i)=>{
        assert.equal(row.stage,'walk-'+(i+1));
        assert.equal(row.players,r.count);
        assert.equal(row.errors,0);
        assert.equal(row.workers,8);
        uint(row.elapsedTicks,105);
        verifyHealth(row.tick,100);
        if(exact){
            const pos=timeline[phases.length+i+1];
            assert.deepEqual(row.span,pos.span);
            end=pos.game;
        }else{assert.equal(row.span,undefined);end+=row.elapsedTicks}
        const v=exact?row.span:row.tick[0],cpu=row.cpu;
        uint(cpu.samples,1);
        uint(cpu.elapsedMs,1000);
        return [end,v.samples,v.tps,v.intervalMs,v.workMs,v.workP95,v.workMax,v.intervalMax,
            v.workOver56,v.intervalOver100,cpu.jvmCores,cpu.mainCores,cpu.regionCores,v.intervalP95];
    });
    const last=r.rows.at(-1);
    return validate({players:r.count,windows:r.windows,mode:r.mode,route,layout,receipt,core:r.core,audit,
        positions,steps,entityPeak:last.entityPeak,hopperPeak:last.hopperPeak,transfers:last.hopperTransfers,
        buffered:last.hopperBuffered??0,spreadMs,flushMs,stopMs:r.stopMs,stages:marks,firstTick,
        coverage:exact?'continuous':'rolling100',intervals,summary:totals(intervals)});
}
export function readTrial(folder,label){
    assert.match(label,/^[a-z][a-z0-9-]{0,23}$/);
    const read=name=>fs.readFileSync(path.join(folder,name));
    const raw=read(label+'.json'),r=JSON.parse(raw),receipt=digest(raw);
    assert.equal(r.label,label);
    let audit=r.audit;
    if(!audit){
        const {hash,...evidence}=JSON.parse(read(label+'-audit.json'));
        assert.equal(hash,receipt);
        audit=evidence;
    }
    return summarize(r,audit,receipt);
}

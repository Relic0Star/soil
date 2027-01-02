// Verifier tests for the two legacy windows and optional exact travel intervals.
import assert from 'node:assert/strict';
import {parseTravelHealth} from './tick-health.mjs';

const line=(window,samples=window)=>
    'health window='+window+' samples='+samples+' gaps=0 tps=20.00 intervalMs=50.00 intervalP95=50.00 intervalMax=75.00'+
    ' intervalOver100=0 workMs=10.01 workP95=20.34 workMax=24.61 workOver56=0 workOver50=0';
const standard=line(100)+'\n'+line(1200,563)+'\n';
const legacy=standard.replaceAll(' workOver50=0','');
const frame=line(46)+' cursor=5046\n'+standard;
assert.deepEqual(parseTravelHealth(legacy,undefined,false).metrics.map(m=>m.window),[100,1200]);
assert.equal(parseTravelHealth('health cursor=5000\n'+standard,undefined,true).next,5000);
const measured=parseTravelHealth(frame,5000,true);
assert.equal(measured.next,5046);
assert.equal(measured.span.samples,46);
assert.equal(measured.span.workOver50,0);
for(const bad of [
    frame.replace('cursor=5046','cursor=5047'),frame.replace('cursor=5046','cursor=5000'),
    frame.replace('window=46','window=100'),frame.replace('samples=46','samples=45'),
    frame.replace('gaps=0','gaps=1'),frame.replace('workOver56=0','workOver56=1'),
    frame.replace('intervalMs=50.00','intervalMs=90.00'),frame.replace('workMax=24.61','workMax=100.00'),
    frame.replace('cursor=5046','cursor=5046 cursor=5046'),frame.replace('workOver50=0 ',''),
    frame.replace('cursor=5046','cursor=9007199254740994'),frame.replace('tps=20.00','tps=19.00'),
    frame.replace('workOver50=0','workOver50=0 bad=1'),frame.replace('samples=563','samples=7')
]) assert.throws(()=>parseTravelHealth(bad,5000,true),assert.AssertionError);
assert.throws(()=>parseTravelHealth(standard,5000,true),assert.AssertionError);
assert.throws(()=>parseTravelHealth(frame,undefined,true),assert.AssertionError);
console.log('PASS legacy and exact travel windows, 16 rejected records');

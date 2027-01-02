import assert from 'node:assert/strict';

const metrics=['window','samples','gaps','tps','intervalMs','intervalP95','intervalMax','intervalOver100',
   'workMs','workP95','workMax','workOver56'];
function verifyRow(row,minimum){
   assert.deepEqual(Object.keys(row),metrics);
   for(const key of metrics)assert.ok(Number.isFinite(row[key])&&row[key]>=0,key);
   for(const key of ['samples','gaps','intervalOver100','workOver56'])assert.ok(Number.isSafeInteger(row[key]),key);
   assert.ok(row.samples>=Math.min(row.window,minimum)&&row.samples<=row.window);
   assert.equal(row.gaps,0);
   assert.ok(row.intervalOver100<=row.samples && row.workOver56<=row.samples);
   assert.ok(row.intervalMs>0 && row.tps<=20 && row.tps>0);
   assert.ok(row.workMs<=row.intervalMs && row.workP95<=row.intervalP95 && row.workMax<=row.intervalMax);
   for(const key of ['work','interval']){
      assert.ok(row[key+'Max']>=Math.max(row[key+'P95'],row[key+'Ms']));
   }
   assert.ok(Math.abs(row.tps-Math.min(20,1000/row.intervalMs))<.012,'invalid interval to TPS conversion');
}
export function verifySpan(values){
   const {workOver50,cursor,...row}=values;
   assert.ok(Number.isSafeInteger(cursor)&&cursor>0);
   assert.ok(Number.isSafeInteger(row.window)&&row.window>0&&row.window<=1200);
   assert.equal(row.samples,row.window);
   assert.equal(workOver50,row.workOver56);
   verifyRow(row,row.window);
   return values;
}
export function verifyHealth(rows,minimum=1){
   assert.deepEqual(rows.map(x=>x.window),[100,1200]);
   for(const row of rows)verifyRow(row,minimum);
   assert.equal(rows[0].samples,Math.min(rows[1].samples,100));
   return rows;
}
export function parseHealth(text,minimum=1){
   const rows=[...text.matchAll(/\bhealth window=\d+[^\r\n]*?workOver56=\d+/g)].map(x=>{
      const pairs=[...x[0].matchAll(/\b([a-zA-Z0-9]+)=([0-9.]+)(?=\s|$)/g)];
      assert.equal(pairs.length,metrics.length);
      return Object.fromEntries(pairs.map(([,k,n])=>[k,Number(n)]));
   });
   return verifyHealth(rows,minimum);
}

// The legacy pair of rolling windows is still checked independently. On the
// development core, exact windows also cover the intervals between samples.
export function parseTravelHealth(text,cursor,modern=true){
   if(!modern)return {metrics:parseHealth(text),span:null,next:undefined};
   const stamps=[...text.matchAll(/\bcursor=(\d+)(?=\s|$)/g)];
   assert.equal(stamps.length,1,'one measurement cursor required');
   const next=Number(stamps[0][1]);
   assert.ok(Number.isSafeInteger(next)&&next>0);
   let span=null;
   if(cursor===undefined){
      assert.match(text,/\bhealth cursor=\d+(?=\s|$)/);
   } else {
      assert.ok(Number.isSafeInteger(cursor)&&cursor>0&&cursor<next&&next-cursor<=1200);
      const line=text.match(/\bhealth window=\d+[^\r\n]+? workOver50=\d+ cursor=\d+(?=\s|$)/)?.[0];
      assert.ok(line,'missing or discontinuous tick interval');
      const numbers=[...line.matchAll(/\b([a-zA-Z0-9]+)=([0-9.]+)(?=\s|$)/g)];
      assert.deepEqual(numbers.map(([,k])=>k),[...metrics,'workOver50','cursor']);
      const values=Object.fromEntries(numbers.map(([,k,n])=>[k,Number(n)]));
      assert.equal(values.cursor,next);
      assert.equal(values.window,next-cursor);
      span=verifySpan(values);
      text=text.replace(line,'');
   }
   return {metrics:parseHealth(text),span,next};
}

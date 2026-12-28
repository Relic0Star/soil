import assert from 'node:assert/strict';

const metrics=['window','samples','gaps','tps','intervalMs','intervalP95','intervalMax','intervalOver100',
   'workMs','workP95','workMax','workOver54'];
export function verifyHealth(rows,minimum=1){
   assert.deepEqual(rows.map(x=>x.window),[100,1200]);
   for(const row of rows) {
      assert.deepEqual(Object.keys(row),metrics);
      for(const key of metrics)assert.ok(Number.isFinite(row[key])&&row[key]>=0,key);
      for(const key of ['samples','gaps','intervalOver100','workOver54'])assert.ok(Number.isSafeInteger(row[key]),key);
      assert.ok(row.samples>=Math.min(row.window,minimum)&&row.samples<=row.window);
      assert.equal(row.gaps,0);
      assert.ok(row.intervalOver100<=row.samples && row.workOver54<=row.samples);
      assert.ok(row.intervalMs>0 && row.tps<=20 && row.tps>0);
      assert.ok(row.workMs<=row.intervalMs && row.workP95<=row.intervalP95 && row.workMax<=row.intervalMax);
      for(const key of ['work','interval']){
         assert.ok(row[key+'Max']>=Math.max(row[key+'P95'],row[key+'Ms']));
      }
      assert.ok(Math.abs(row.tps-Math.min(20,1000/row.intervalMs))<.012,'invalid interval to TPS conversion');
   }
   assert.equal(rows[0].samples,Math.min(rows[1].samples,100));
   return rows;
}
export function parseHealth(text,minimum=1){
   const rows=[...text.matchAll(/\bhealth window=\d+[^\r\n]*?workOver54=\d+/g)].map(x=>{
      const pairs=[...x[0].matchAll(/\b([a-zA-Z0-9]+)=([0-9.]+)(?=\s|$)/g)];
      assert.equal(pairs.length,metrics.length);
      return Object.fromEntries(pairs.map(([,k,n])=>[k,Number(n)]));
   });
   return verifyHealth(rows,minimum);
}

import assert from 'node:assert/strict';
import {setTimeout as delay} from 'node:timers/promises';

// A client socket can close well before the server processes its disconnect.
// Keep the former 1.7 s settling period for comparable flush measurements.
// Never force a logout or proceed to save while the server still lists a user.
export async function waitForEmpty(read,expected,{now=()=>performance.now(),wait=delay}={}) {
    assert.ok(Number.isSafeInteger(expected)&&expected>0);
    const start=now();
    let previous=expected,remaining,polls=0;
    await wait(1700);
    for(;;){
        const lines=await read();
        const rows=[...lines.matchAll(/\bThere are (\d+) of a max of (\d+)(?=\s|$)/g)];
        assert.equal(rows.length,1,'Ambiguous player list during disconnect');
        const count=Number(rows[0][1]);
        assert.equal(Number(rows[0][2]),expected,'Player limit changed');
        assert.ok(count<=previous,'Unexpected connection during shutdown');
        if(polls++===0)remaining=count;
        const elapsedMs=Math.ceil(now()-start);
        assert.ok(elapsedMs>=0 && elapsedMs<=45000,'Server disconnects exceeded time limit');
        if(count===0)return {elapsedMs,polls,remaining};
        previous=count;
        await wait(250);
    }
}

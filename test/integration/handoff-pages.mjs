import assert from 'node:assert/strict';

const trace='regionforge handoffs';
// The dedicated console prefixes each command response with Log4j metadata.
export async function page(batch,limit,before=0) {
    const out=await batch(trace+' show '+limit+' json'+(before?' before '+before:''));
    const rows=out.split(/\r?\n/).map(l=>l.slice(l.indexOf('{'))).filter(l=>l.startsWith('{"type":"handoff')).map(s=>JSON.parse(s));
    const [header,...events]=rows;
    assert.equal(header?.type,'handoffs');
    assert.equal(header.schema,1);
    assert.equal(header.unavailable,0);
    assert.equal(header.returned,events.length);
    assert.ok(events.length<=limit);
    assert.equal(header.total,header.retained+header.overwritten);
    for(const e of events){
        assert.equal(e.type,'handoff');
        assert.ok(Number.isSafeInteger(e.sequence)&&e.sequence>0);
        assert.ok(Number.isSafeInteger(e.timestampMs)&&e.timestampMs>0);
        assert.equal(e.outcome,'SUCCESS');
        assert.match(e.sourceThread,/^RegionForge-Region-\d+$/);
        assert.ok(e.sourceId>0&&e.targetId>0&&e.sourceId!==e.targetId);
        assert.ok(e.queueUs>=0&&e.executionUs>=0&&e.totalUs+.001>=e.queueUs+e.executionUs);
        // Earlier schema 1 captures predate resumeUs. The live probe in handoffs.mjs requires it.
        if(e.resumeUs!==undefined){
            assert.ok(Number.isFinite(e.resumeUs)&&e.resumeUs>=0);
            assert.ok(Math.abs(e.totalUs-(e.queueUs+e.executionUs+e.resumeUs))<=.001);
        }
        assert.notEqual(e.operation,'OTHER');
    }
    return {header,events};
}

export async function readFrozen(batch) {
    const rows=[];
    let cursor=0, first;
    do {
        const {header,events}=await page(batch,32,cursor);
        assert.equal(header.recording,false);
        first??=header;
        assert.equal(header.total,first.total);
        assert.equal(header.retained,first.retained);
        assert.equal(events.length,Math.min(32,first.retained-rows.length),'Incomplete handoff page');
        for(const event of events) {
            assert.equal(event.sequence,first.total-rows.length);
            rows.push(event);
        }
        cursor=header.nextBefore;
        assert.equal(cursor,rows.length<first.retained?rows.at(-1).sequence:0);
    } while(cursor);
    assert.equal(rows.length,first.retained);
    return {header:first,rows};
}

import assert from 'node:assert/strict';

const events=['PlayerInteractEvent','BlockBreakEvent','BlockPlaceEvent','BlockMultiPlaceEvent',
    'InventoryOpenEvent','InventoryCloseEvent','InventoryClickEvent','InventoryDragEvent',
    'PlayerPickupItemEvent','EntityPickupItemEvent','PlayerDropItemEvent','PlayerSwapHandItemsEvent','PlayerItemHeldEvent',
    'PlayerCommandSendEvent','InventoryMoveItemEvent','InventoryPickupItemEvent',
    'PlayerBucketFillEvent','PlayerBucketEmptyEvent','PlayerInteractEntityEvent','PlayerInteractAtEntityEvent',
    'PlayerArmorStandManipulateEvent','PlayerItemFrameChangeEvent'];
const parse=log=>[...log.matchAll(/^\[\d\d:\d\d:\d\d\] \[Server thread\/INFO\] \[minecraft\/MinecraftServer\]: ((?:event=|\{"schema":1,"scope":"bridge",)[^\r\n]*)\r?\n/gm)]
    .map(m=>m[1]);

function decode(lines) {
    const rows=lines.map(line=>JSON.parse(line));
    assert.deepEqual(rows.map(r=>r.event),events);
    for (const row of rows) {
        assert.deepEqual(Object.keys(row),['schema','scope','event','registered','dispatched','cancelled','failed','lastTick','lastResult']);
        assert.equal(row.schema,1);
        assert.equal(row.scope,'bridge');
        for (const field of ['registered','dispatched','cancelled','failed'])
            assert.ok(Number.isSafeInteger(row[field]) && row[field]>=0,field);
        assert.ok(row.cancelled+row.failed<=row.dispatched);
        assert.equal(row.failed,0,row.event);
        assert.ok(Number.isSafeInteger(row.lastTick));
        if (!row.dispatched) {
            assert.equal(row.lastTick,-1);
            assert.equal(row.lastResult,'none');
        } else {
            assert.ok(row.lastTick>=0 && ['returned','cancelled'].includes(row.lastResult));
        }
    }
    return rows;
}

function verifyText(snapshot,lines) {
    const text=snapshot.map(r=>'event='+r.event+' registered='+r.registered+' dispatched='+r.dispatched+
        ' cancelled='+r.cancelled+' failed='+r.failed+' lastTick='+r.lastTick+' lastResult='+r.lastResult);
    assert.deepEqual(lines,text);
}

export async function readEvents({say,until,log},initial) {
    const start=log().length;
    if (!initial) say('soilplugins events');
    say('soilplugins events json');
    const rows=()=>parse(log().slice(start));
    const n=events.length;
    await until(()=>rows().length>=(initial?n:2*n),'bridge event diagnostics',10000,false);
    const output=rows();
    const snapshot=decode(initial?output:output.slice(n));
    if (initial) assert.ok(snapshot.every(r=>r.dispatched===0),'startup inherited previous event totals');
    else verifyText(snapshot,output.slice(0,n));
    return snapshot;
}

export function verifyEvents(proof,log) {
    const all=parse(log);
    const n=events.length;
    assert.equal(all.length,n*3);
    assert.deepEqual(proof.initial,decode(all.slice(0,n)));
    assert.ok(proof.initial.every(r=>r.dispatched===0),'startup inherited previous event totals');
    assert.deepEqual(proof.final,decode(all.slice(2*n)));
    verifyText(proof.final,all.slice(n,2*n));
    const rows=Object.fromEntries(proof.final.map(row=>[row.event,row]));
    // Five ordinary drops, two intercepted by the mod. The Forge-cancelled
    // swap and the unrepresentable native stack must not create Bukkit events.
    for (const [name,dispatched,cancelled] of [['PlayerDropItemEvent',7,2],['PlayerSwapHandItemsEvent',9,1]])
        assert.deepEqual([rows[name].dispatched,rows[name].cancelled],[dispatched,cancelled],name);
    const held=rows.PlayerItemHeldEvent;
    assert.equal(proof.initial.find(r=>r.event===held.event).registered,0);
    assert.deepEqual([held.registered,held.dispatched,held.cancelled,held.failed,held.lastResult],
        [0,9,1,0,'returned'],'temporary selection listeners');
    const tree=rows.PlayerCommandSendEvent;
    assert.equal(proof.initial.find(r=>r.event===tree.event).registered,1);
    assert.deepEqual([tree.registered,tree.dispatched,tree.cancelled,tree.failed,tree.lastResult],
        [0,12,0,0,'returned'],'bounded permission retries, attachment revoke, explicit dispatch, respawn, transfers and nested refresh');
    for (const name of ['InventoryOpenEvent','InventoryClickEvent','InventoryDragEvent','BlockBreakEvent',
        'PlayerPickupItemEvent','EntityPickupItemEvent'])
        assert.ok(rows[name].cancelled>0,'missing cancellation for '+name);
    assert.ok(rows.InventoryCloseEvent.dispatched>0 && rows.InventoryCloseEvent.cancelled===0);
    for (const [name,count,cancelled] of [['PlayerBucketFillEvent',7,2],['PlayerBucketEmptyEvent',5,2],
        ['PlayerInteractEntityEvent',9,3],['PlayerInteractAtEntityEvent',7,1],['PlayerArmorStandManipulateEvent',9,4],
        ['PlayerItemFrameChangeEvent',8,4]]) {
        const row=rows[name];
        assert.equal(proof.initial.find(r=>r.event===name).registered,0);
        assert.deepEqual([row.registered,row.dispatched,row.cancelled,row.failed,row.lastResult],
            [0,count,cancelled,0,'returned'],name);
    }
    // A cancelled hopper retries on subsequent ticks. Edits are vetoed after dispatch,
    // so only the explicit cancellations are counted as cancelled Bukkit events.
    for (const name of ['InventoryMoveItemEvent','InventoryPickupItemEvent']) {
        const row=rows[name];
        assert.equal(proof.initial.find(r=>r.event===name).registered,0);
        assert.deepEqual([row.registered,row.failed,row.lastResult],[0,0,'returned'],name);
        if (name==='InventoryPickupItemEvent') {
            assert.ok(row.cancelled>=3,'two same-tick cancellations and at least one veto on retry');
            assert.equal(row.dispatched-row.cancelled,3,'powered scan, full and partial pickup');
        } else {
            assert.ok(row.cancelled>=4 && row.dispatched-row.cancelled>=8,'single and double chest routes, edits and retries');
        }
    }
}

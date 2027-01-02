import assert from 'node:assert/strict';

const callbacks=['pending','replaced','released','delivered','complete'];
const work=['CAPTURED_CLOSING','LATE_COMPLETE','CAPTURED_CURRENT','CURRENT_COMPLETE'];
const messages=chat=>chat.filter(p=>p.text.startsWith('WITNESS preview '))
    .map(p=>[p.text.slice('WITNESS preview '.length),p.overlay]);
const stages=log=>[...log.matchAll(/\bSOIL_PREVIEW_([A-Z_]+)\r?$/gm)].map(m=>m[1]);

export function verifyMenuPreview(proof,log,chat) {
    assert.deepEqual(messages(chat),callbacks.map(s=>[s,false]));
    assert.deepEqual(stages(log),work);
    const {windows}=proof;
    assert.equal(windows.length,2);
    assert.ok(windows[0]!==windows[1] && windows.every(n=>Number.isInteger(n)&&n>0&&n<=100));
    assert.deepEqual(proof,{windows,closed:windows,initial:1,afterLate:1,delivered:42,callbacks,work,committed:8});
}

// Deliberately release the old response after reopening the same inventory.
export async function exerciseMenuPreview({bot,chat,send,say,until,log,plain}) {
    const opens=[],closed=[],updates=[];
    const handlers={
        open_window:p=>opens.push(p),close_window:p=>closed.push(p.windowId),
        window_items:p=>{if(p.windowId>0)updates.push(p)},
        set_slot:p=>{if(p.windowId>0 && p.slot===0)updates.push(p)}
    };
    const wait=(fn,label)=>until(fn,'region preview '+label,15000,false);
    const item=p=>p.items?p.items[0]:p.item;
    const latest=id=>updates.findLast(p=>p.windowId===id);
    async function command(name,stage) {
        const count=callbacks.indexOf(stage)+1;
        await send('soilinterop preview'+name);
        await wait(()=>messages(chat).length>=count,stage);
        assert.deepEqual(messages(chat),callbacks.slice(0,count).map(s=>[s,false]));
    }
    async function opened(index) {
        await wait(()=>opens[index] && latest(opens[index].windowId),'window '+index);
        const {windowId,inventoryType,windowTitle}=opens[index];
        assert.equal(inventoryType,0);
        assert.equal(plain(JSON.parse(windowTitle)),'Soil Preview');
        const first=updates.find(p=>p.windowId===windowId);
        assert.equal(first.items.length,45);
        assert.deepEqual(first.carriedItem,{present:false});
        assert.ok(first.items.slice(1,9).every(s=>!s.present));
        assert.ok(item(first).present && item(first).itemCount===1);
        return windowId;
    }
    for (const [event,handle] of Object.entries(handlers)) bot.on(event,handle);
    try {
        await command('late','pending');
        const old=await opened(0);
        await wait(()=>stages(log()).includes('CAPTURED_CLOSING'),'captured');
        await command('replace','replaced');
        const current=await opened(1);
        assert.notEqual(current,old);
        assert.deepEqual(closed,[old]);
        const original=item(latest(old));
        assert.deepEqual(item(latest(current)),original);
        await command('release','released');
        await wait(()=>stages(log()).includes('LATE_COMPLETE'),'old computation finished');
        // Fence any outgoing slot packets from the completed stale calculation.
        say('tellraw SoilTester {"text":"menu preview fence"}');
        await wait(()=>chat.some(p=>p.text==='menu preview fence'&&!p.overlay),'old response fence');
        for (const update of updates) assert.deepEqual(item(update),original);
        await command('current','delivered');
        await wait(()=>item(latest(current)).itemCount===42,'current result');
        assert.deepEqual(item(latest(current)),{...original,itemCount:42});
        assert.deepEqual(item(latest(old)),original);
        await command('done','complete');
        await wait(()=>closed.length===2,'both closed');
        assert.equal(opens.length,2);
        say('regionforge status');
        await wait(()=>/\bclockCommitted=8\b/.test(log()),'both additional commits');
        const proof={windows:[old,current],closed,initial:original.itemCount,afterLate:1,
            delivered:item(latest(current)).itemCount,callbacks,work:stages(log()),committed:8};
        verifyMenuPreview(proof,log(),chat);
        return proof;
    } finally {
        for(const [event,handle] of Object.entries(handlers)) bot.removeListener(event,handle);
    }
}

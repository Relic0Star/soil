import assert from 'node:assert/strict';

const empty={present:false};
const stages=['ready','SoilTester 0','SoilAudience 1','SoilTester 3','SoilAudience 1',
    'close SoilTester','close SoilAudience','done'];
const events=log=>[...log.matchAll(/^INFO: WITNESS shared ([^\r\n]+)\r?$/gm)].map(m=>m[1]);
const dragFence='Hello SoilTester dragfence online=2';
const count=item=>item.present?item.itemCount:0;

export function verifySharedMenu(proof,log) {
    assert.deepEqual(events(log),stages);
    // Window IDs are local to each connection and can legitimately coincide.
    const {tester,audience}=proof;
    for(const {windowId,states} of [tester,audience]) {
        assert.ok(Number.isInteger(windowId)&&windowId>0&&windowId<=100);
        assert.equal(states.length,4);
        assert.ok(states.every(n=>Number.isInteger(n)&&n>=0&&n<=32767));
        assert.equal(new Set(states).size,4);
    }
    assert.deepEqual(proof,{events:stages,initial:[4,2],dragFence,
        staleClick:audience.states[0],dragStates:[tester.states[0],tester.states[1]],
        tester:{windowId:tester.windowId,states:tester.states,deltas:[[1,0],[1,2]],
            repairedTop:[0,0,0,0],repairedCursor:4,serverCloses:[]},
        audience:{windowId:audience.windowId,states:audience.states,deltas:[[0,0],[3,4]],
            repairedTop:[0,2,0,0],repairedCursor:0,serverCloses:[audience.windowId]}});
}

export async function exerciseSharedMenu({bot,peer,say,send,until,chat,plain,log}) {
    const wait=(fn,label)=>until(fn,'shared menu '+label,10000,false);
    const detach=[];
    function watch(client,name) {
        const opens=[],updates=[],closed=[];
        const handlers={
            open_window:p=>opens.push(p),
            close_window:p=>closed.push(p.windowId),
            window_items:p=>{if(p.windowId>0)updates.push(p)},
            set_slot:p=>{if(p.windowId>0||p.windowId===-1)updates.push(p)}
        };
        for(const [event,fn] of Object.entries(handlers)) {
            client.on(event,fn);
            detach.push(()=>client.removeListener(event,fn));
        }
        return {client,name,opens,updates,closed};
    }
    const a=watch(bot,'SoilTester'),b=watch(peer,'SoilAudience');
    const peerMessages=[];
    const onMessage=p=>{
        if(p.isActionBar)return;
        try {peerMessages.push(plain(JSON.parse(p.content)))}
        catch {peerMessages.push(p.content)}
    };
    peer.on('system_chat',onMessage);
    detach.push(()=>peer.removeListener('system_chat',onMessage));

    async function witnessed(n) {
        await wait(()=>events(log()).length>=n,stages[n-1]);
        assert.deepEqual(events(log()),stages.slice(0,n));
    }
    function checkPoint(n,first,second) {
        assert.deepEqual(events(log()),stages.slice(0,n));
        assert.equal(a.updates.length,first,'unexpected SoilTester updates');
        assert.equal(b.updates.length,second,'unexpected SoilAudience updates');
        for(const v of [a,b]) {
            assert.equal(v.opens.length,1);
            assert.deepEqual(v.closed,[]);
        }
    }
    async function initial(v) {
        await wait(()=>v.opens.length&&v.updates.length,v.name+' initial contents');
        const {windowId,inventoryType,windowTitle}=v.opens[0];
        assert.equal(inventoryType,1); // generic_9x2
        assert.equal(plain(JSON.parse(windowTitle)),'Soil Shared');
        const p=v.updates[0];
        assert.equal(p.windowId,windowId);
        assert.equal(p.items.length,54);
        assert.deepEqual(p.carriedItem,empty);
        assert.ok(p.items.slice(2,18).every(item=>!item.present));
        return p.items.slice(0,18);
    }
    const state=v=>v.updates.at(-1).stateId;
    function click(v,slot,changes,cursorItem,mode=0,mouseButton=0,stateId=state(v)) {
        v.client.write('window_click',{windowId:v.opens[0].windowId,stateId,slot,mode,mouseButton,
            changedSlots:changes.map(([location,item])=>({location,item})),cursorItem});
    }
    async function receive(v,index) {
        await wait(()=>v.updates.length>index,v.name+' update '+index);
        const p=v.updates[index];
        assert.equal(p.windowId,v.opens[0].windowId);
        assert.notEqual(p.stateId,v.updates[index-1].stateId);
        return p;
    }
    async function delta(v,index,slot,item) {
        const p=await receive(v,index);
        assert.equal(p.slot,slot);
        assert.deepEqual(p.item,item);
    }
    async function repaired(v,top,cursor) {
        const p=await receive(v,2);
        // A returning tester can have opaque Forge stacks in the bottom 36 slots.
        // Compare the exact protocol objects from this connection, never copy them
        // into a prediction or compare one player's inventory with the other's.
        assert.deepEqual(p.items,[...top,...v.updates[0].items.slice(18)]);
        assert.deepEqual(p.carriedItem,cursor);
    }
    function receipt(v) {
        const [first,otherPickup,repair,otherPlace]=v.updates;
        return {windowId:first.windowId,states:v.updates.map(p=>p.stateId),
            deltas:[otherPickup,otherPlace].map(p=>[p.slot,count(p.item)]),
            repairedTop:repair.items.slice(0,4).map(count),repairedCursor:count(repair.carriedItem),
            serverCloses:v.closed};
    }
    try {
        await send('soilhello share');
        await witnessed(1);
        const top=await initial(a);
        assert.deepEqual(await initial(b),top);
        const [copper,iron]=top;
        assert.deepEqual([count(copper),count(iron)],[4,2]);
        assert.ok([copper,iron].every(s=>Number.isInteger(s.itemId)&&s.itemId>0));
        assert.notEqual(copper.itemId,iron.itemId);
        checkPoint(1,1,1);

        const staleClick=state(b);
        click(a,0,[[0,empty]],copper);
        await witnessed(2);
        await delta(b,1,0,empty);
        checkPoint(2,1,2);
        // Reproduce the pickup B predicted before receiving A's slot delta.
        click(b,0,[[0,empty]],copper,0,0,staleClick);
        await repaired(b,[empty,...top.slice(1)],empty);
        checkPoint(2,1,3);

        const dragStates=[state(a)];
        click(a,-999,[],copper,5,0);
        for(const slot of [2,3])click(a,slot,[],copper,5,1);
        // A command on the same connection cannot overtake A's pending drag.
        // Wait for its actual reply before sending the competing click from B.
        const from=chat.length;
        await send('soilhello dragfence');
        const reply=()=>chat.slice(from).find(p=>!p.overlay&&p.text===dragFence);
        await wait(reply,'drag start command reply');
        checkPoint(2,1,3);
        click(b,1,[[1,empty]],iron);
        await witnessed(3);
        await delta(a,1,1,empty);
        checkPoint(3,2,3);

        // The packet revision is current. The gesture itself predates B's edit.
        dragStates.push(state(a));
        const half={...copper,itemCount:2};
        click(a,-999,[[2,half],[3,half]],empty,5,2);
        await repaired(a,Array(18).fill(empty),copper);
        checkPoint(3,3,3);
        click(a,3,[[3,copper]],empty);
        await witnessed(4);
        await delta(b,3,3,copper);
        checkPoint(4,3,4);
        click(b,1,[[1,iron]],empty);
        await witnessed(5);
        await delta(a,3,1,iron);
        checkPoint(5,4,4);

        bot.write('close_window',{windowId:a.opens[0].windowId});
        await witnessed(6);
        checkPoint(6,4,4);
        await send('soilhello shareend');
        await witnessed(8);
        const done='shared menu close fence';
        say('tellraw @a '+JSON.stringify({text:done}));
        await wait(()=>chat.some(p=>!p.overlay&&p.text===done)&&peerMessages.includes(done),'both close fences');
        assert.equal(a.opens.length,1);
        assert.equal(b.opens.length,1);
        const proof={events:events(log()),initial:[count(copper),count(iron)],dragFence:reply().text,
            staleClick,dragStates,tester:receipt(a),audience:receipt(b)};
        verifySharedMenu(proof,log());
        return proof;
    } finally {
        for(const remove of detach)remove();
    }
}

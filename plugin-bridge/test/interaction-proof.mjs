import assert from 'node:assert/strict';

// A request counts only when the bridge logs, protocol client and server-side
// block and inventory checks agree. The same sequence runs after restart.
export const interactionStages=Object.freeze([
    'WITNESS transitive dependency SoilWelcome',
    'WITNESS click left 5','WITNESS click left 6','WITNESS click left 7','WITNESS protected STONE',
    'WITNESS click left 8','WITNESS allowed 8','SOIL_BLOCK_PROOF',
    'WITNESS click right 5 HAND','WITNESS click right 6 HAND','WITNESS placement 6 HAND',
    'WITNESS click right 7 OFF_HAND','WITNESS placement 7 OFF_HAND','WITNESS click right 8 HAND',
    'WITNESS placement 8 HAND','SOIL_CLICK_FORGE_DENY','WITNESS click right 10 HAND','SOIL_PLACE_PROOF',
    'SOIL_CLICK_MOD_DENY','WITNESS click replaced target','WITNESS click replaced item',
    'SOIL_CLICK_PROOF','WITNESS click replaced item used','SOIL_CLICK_READY',
    'WITNESS click native deny','WITNESS click native allow','SOIL_NATIVE_PLACE',
    'SOIL_CLICK_SPECTATOR','WITNESS click spectator deny','SOIL_CLICK_CLOSED',
    'WITNESS click spectator allow','one spectator chest opened','SOIL_CLICK_DONE'
]);
const witness=/^WITNESS (?:transitive dependency |click |placement |protected |allowed )/;
const server=/^SOIL_(?:CLICK_|BLOCK_PROOF|PLACE_PROOF|NATIVE_PLACE)/;
const extra=s=>s.startsWith('WITNESS transitive dependency ')||s.startsWith('WITNESS click ')||s.startsWith('SOIL_CLICK_')||s.startsWith('one spectator chest ');
export const interactionChecks=interactionStages.filter(extra).length;
export const expectedInteractions=Object.freeze({
    transitiveImports:1,left:4,right:10,offHand:1,placements:3,forgeDenials:1,nativeBlockDenied:1,
    nativeItemDenied:1,nativeItemPlaced:1,targetReplaced:1,handReplaced:1,
    spectatorDenied:1,spectatorOpened:1
});

export function verifyInteractions({mark,clickWindows,chat},log) {
    assert.deepEqual(chat.filter(p=>p.text.startsWith('window check ')).map(p=>[p.text,p.overlay]),
        ['SPECTATOR','CLOSED','DONE'].map(token=>['window check SOIL_CLICK_'+token,false]));
    // Keep the published milestone schema stable. Live evidence additionally
    // requires the matching native close packet and exactly one plugin callback.
    const id=clickWindows?.opened?.[0];
    assert.ok(Number.isInteger(id)&&id>0,'expected a server-assigned window ID');
    assert.deepEqual(clickWindows,{denied:0,opened:[id],closed:[id]},'incorrect spectator windows');
    assert.deepEqual(mark.filter(s=>witness.test(s)||server.test(s)||extra(s)),interactionStages);
    // java.util.logging and the server logger use separate pipes. Only compare
    // order within a pipe. The client markers establish causal order across them.
    const plugin=[],native=[];
    for (const line of log.split(/\r?\n/)) {
        const entry=/^INFO: (WITNESS .+)$/.exec(line)?.[1];
        if (entry && witness.test(entry)) plugin.push(entry);
        const message=/^\[\d\d:\d\d:\d\d\] \[Server thread\/INFO\] \[(?:SoilCheck\/\]: |minecraft\/MinecraftServer\]: (?:\[Not Secure\] )?\[Server\] )(SOIL_\w+)$/.exec(line)?.[1];
        if (!message || !server.test(message)) continue;
        assert.equal(line.includes('[SoilCheck/]: '),/^SOIL_CLICK_(FORGE|MOD)_/.test(message),'wrong click source');
        // The native placement probe polls the block with "execute if".
        if (message==='SOIL_NATIVE_PLACE' && native.at(-1)===message) continue;
        native.push(message);
    }
    assert.deepEqual(plugin,[...interactionStages.filter(s=>witness.test(s)),'WITNESS click spectator close']);
    assert.deepEqual(native,interactionStages.filter(s=>server.test(s)));
    return {...expectedInteractions};
}

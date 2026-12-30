import assert from 'node:assert/strict';
import {verifyInteractions,interactionStages,interactionChecks,expectedInteractions} from './interaction-proof.mjs';

const row={mark:[...interactionStages],clickWindows:[0,1],
    chat:['SPECTATOR','CLOSED','DONE'].map(x=>({text:'window check SOIL_CLICK_'+x,overlay:false}))};
const prefix='[04:02:01] [Server thread/INFO] ';
const journal=entry=>entry.startsWith('WITNESS ')?'INFO: '+entry:
    prefix+(/^SOIL_CLICK_(FORGE|MOD)_/.test(entry)?'[SoilCheck/]: ':'[minecraft/MinecraftServer]: [Not Secure] [Server] ')+entry;
const lines=row.mark.filter(s=>s!=='one spectator chest opened').map(journal);
const log=lines.join('\r\n');
assert.equal(interactionChecks,25);
assert.deepEqual(verifyInteractions(row,log),expectedInteractions);
assert.deepEqual(verifyInteractions(row,log.replaceAll('[Not Secure] ','').replaceAll('\r\n','\n')),expectedInteractions);
assert.deepEqual(verifyInteractions(row,log.replace('SOIL_NATIVE_PLACE','SOIL_NATIVE_PLACE\n'+journal('SOIL_NATIVE_PLACE'))),expectedInteractions);

let negative=0;
function reject(change,trace=log) {
    assert.throws(()=>verifyInteractions({...row,...change},trace),assert.AssertionError);
    negative++;
}
for(const clickWindows of [undefined,[],[0],[1,1],[0,0],[0,2],[0,1,1],['0',1]]) reject({clickWindows});
reject({chat:row.chat.slice(1)});
reject({chat:row.chat.slice().reverse()});
reject({chat:row.chat.map(p=>({...p,overlay:true}))});
for(const [key,base] of [['mark',row.mark],['log',lines]]) {
    const bad=mutated=>key==='mark'?reject({mark:mutated}):reject({},mutated.join('\n'));
    for(const [i,v] of base.entries()) {
        bad(base.filter((_,k)=>k!==i));
        if (key==='mark' || !v.endsWith('SOIL_NATIVE_PLACE')) bad([...base.slice(0,i),v,...base.slice(i)]);
        const other=base.slice();
        other[i]=v+' INVALID';
        bad(other);
    }
    bad(base.slice().reverse());
}
for(const unexpected of ['WITNESS placement 10 HAND','WITNESS click right 9 HAND','WITNESS allowed 5','SOIL_CLICK_MOD_ALLOW'])
    reject({},log+'\n'+journal(unexpected));
reject({},log.replace('[Server thread/INFO]','[Region-1/INFO]'));
reject({},log.replace('INFO: WITNESS click left 5','[chat] WITNESS click left 5'));
reject({},log.replace('[SoilCheck/]: SOIL_CLICK_MOD_DENY','[minecraft/MinecraftServer]: [Server] SOIL_CLICK_MOD_DENY'));
console.log('PASS block interactions on Forge and Bukkit, '+negative+' invalid traces rejected');

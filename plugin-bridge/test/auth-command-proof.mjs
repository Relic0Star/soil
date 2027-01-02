import assert from 'node:assert/strict';
import {observeAuthCommandCounts} from './command-visibility.mjs';

// Counts include plain and namespaced roots. The fixture grants ping and
// balance after registration and restores both before the first logout.
const restricted={login:6,register:4,logout:0,ping:0,balance:0,trigger:0};
const registered={...restricted,logout:2,trigger:1};
const granted={...registered,ping:12,balance:12};
const initial=['fresh','register','granted','logout','relogin','reconnect','reconnect-login'];
const returning=['restart','restart-login'];
const connections=new Set(['fresh','reconnect','restart']);
const unlocks=new Set(['register','relogin','reconnect-login','restart-login']);
const expected=stage=>connections.has(stage)||stage==='logout'?restricted:stage==='register'?registered:granted;

export function verifyAuthCommandProof(proof,restart) {
    assert.equal(typeof restart,'boolean');
    const sequence=restart?returning:initial;
    assert.equal(proof.steps.length,sequence.length);
    const steps=sequence.map((stage,i)=>{
        const {before,packets}=proof.steps[i];
        assert.ok(Number.isSafeInteger(before) && Number.isSafeInteger(packets) && packets>before,
            stage+' requires a fresh command tree');
        if (connections.has(stage)) assert.equal(before,0);
        else assert.ok(before>=proof.steps[i-1].packets,stage+' packet order');
        return {stage,before,packets,...expected(stage)};
    });
    assert.deepEqual(proof,{restart,steps});
}

// This observer never sends commands. Only the existing authentication flow
// advances it. A reconnect starts a new counter and drops the old observer.
export function authCommandProof(restart,wait) {
    const sequence=restart?returning:initial,steps=[];
    const next=()=>sequence[steps.length];
    let observer,before;
    async function sample(stage,after) {
        assert.equal(stage,next(),'unexpected authentication stage');
        assert.ok(observer && Number.isSafeInteger(after),'missing command tree baseline');
        const counts=expected(stage);
        try {
            await wait(()=>observer.count>after &&
                Object.entries(counts).every(([key,count])=>observer.latest[key]===count),
                'AuthMe command tree '+stage);
        } catch (error) {
            error.message+=' packets='+observer.count+' counts='+JSON.stringify(observer.latest);
            throw error;
        }
        if (connections.has(stage)) assert.deepEqual(observer.initial,counts,stage+' first command tree');
        assert.deepEqual(observer.latest,counts,stage+' latest command tree');
        steps.push({stage,before:after,packets:observer.count,...observer.latest});
    }
    return {
        observe(bot) {
            assert.ok(!observer && connections.has(next()),'unexpected authentication connection');
            observer=observeAuthCommandCounts(bot);
        },
        async locked(stage) {
            assert.ok(connections.has(stage)||stage==='logout');
            await sample(stage,stage==='logout'?before:0);
            before=undefined;
        },
        beforeUnlock(first) {
            assert.ok(unlocks.has(next()) && before===undefined);
            assert.equal(first,next()==='register');
            assert.deepEqual(observer.latest,restricted,'locked command tree before authentication');
            before=observer.count;
        },
        async unlocked() {
            const stage=next();
            assert.ok(unlocks.has(stage));
            await sample(stage,before);
            before=undefined;
            if (stage==='relogin') observer=undefined;
        },
        async beforeLogout() {
            await sample('granted',steps.at(-1).packets);
            before=observer.count;
        },
        finish() {
            const proof={restart,steps};
            verifyAuthCommandProof(proof,restart);
            return proof;
        }
    };
}

import assert from 'node:assert/strict';
import {readEvents} from './event-proof.mjs';

// Plain and namespaced AuthMe roots, plus a non-OP vanilla command.
// This fixture has neither an Essentials grant nor a Bukkit tree listener.
const locked={login:6,register:4,logout:0,ping:0,balance:0,trigger:0};
const unlocked={...locked,logout:2,trigger:1};
const stages=restart=>restart?['restart','restart-login']:['fresh','register','logout','relogin'];
const allowed=stage=>stage==='register'||stage==='relogin'||stage==='restart-login';
const noListener={registered:0,dispatched:0,cancelled:0,failed:0};

export function verifyAuthOnly(proof,restart) {
    assert.equal(typeof restart,'boolean');
    const steps=stages(restart).map((stage,i)=>({
        stage,before:i,packets:i+1,...(allowed(stage)?unlocked:locked),
        registrationNotice:stage==='register',loginNotice:allowed(stage),logoutNotice:stage==='logout',
        listAllowed:allowed(stage),listDenied:!allowed(stage)
    }));
    assert.deepEqual(proof,{restart,initial:noListener,steps,final:noListener});
}

export async function exerciseAuthOnly({restart,alice,connect,reply,wait,say,log,leave,secret,check}) {
    assert.equal(typeof restart,'boolean');
    assert.ok(typeof secret==='string' && secret.length>0,'missing throwaway credential');
    async function treeEvents(initial) {
        const rows=await readEvents({say,until:wait,log},initial);
        const {registered,dispatched,cancelled,failed}=rows.find(r=>r.event==='PlayerCommandSendEvent');
        const counts={registered,dispatched,cancelled,failed};
        assert.deepEqual(counts,noListener,'unexpected Bukkit command tree listener or dispatch');
        return counts;
    }
    const initial=await treeEvents(true),steps=[];
    const c=await connect(alice),trees=c.authCommands;
    assert.ok(trees,'attach the command observer before the first packet');
    const success=/Successful login!/i,registered=/Successfully registered/i,loggedOut=/Logged out successfully/i;
    const accepted=/^commands\.list\.players/i,denied=/must be authenticated/i;
    for (const stage of stages(restart)) {
        // A single tree per transition lets us account for every packet, even
        // if an incorrect tree is immediately followed by a corrected one.
        const before=steps.length?trees.count:0;
        assert.equal(before,steps.length,stage+' unexpected command tree before transition');
        const from=c.text.length;
        if (stage==='logout') {
            await reply(c,'logout',loggedOut,'AuthMe logout');
        } else if (stage==='register') {
            await reply(c,'register '+secret+' '+secret,success,'AuthMe registration login');
            await wait(()=>c.text.slice(from).some(line=>registered.test(line)),'AuthMe registration notice');
        } else if (allowed(stage)) {
            await reply(c,'login '+secret,success,'AuthMe saved account login');
        }
        await wait(()=>trees.count>before,'AuthMe command tree '+stage);
        assert.equal(trees.count,before+1,stage+' command packet count');
        const expected=allowed(stage)?unlocked:locked;
        if (!before) assert.deepEqual(trees.initial,locked,stage+' first command tree');
        assert.deepEqual(trees.latest,expected,stage+' command roots');
        const notice=pattern=>c.text.slice(from).some(line=>pattern.test(line));
        const registrationNotice=notice(registered),loginNotice=notice(success),logoutNotice=notice(loggedOut);

        // Check execution independently, using only replies to this request.
        const start=c.text.length;
        await reply(c,'list',allowed(stage)?accepted:denied,'vanilla list '+stage);
        const listAllowed=c.text.slice(start).some(line=>accepted.test(line));
        const listDenied=c.text.slice(start).some(line=>denied.test(line));
        assert.equal(listAllowed,allowed(stage),stage+' list execution');
        assert.equal(listDenied,!allowed(stage),stage+' list denial');
        assert.equal(trees.count,before+1,stage+' unexpected extra command tree');
        steps.push({stage,before,packets:trees.count,...trees.latest,
            registrationNotice,loginNotice,logoutNotice,listAllowed,listDenied});
    }
    const final=await treeEvents(false);
    await leave(c);
    assert.equal(trees.count,steps.length,'unexpected command tree at disconnect');
    const proof={restart,initial,steps,final};
    verifyAuthOnly(proof,restart);
    check(restart?'authme-only-restart-login':'authme-only-register-logout-relogin');
    check('authme-only-no-command-listener');
    return proof;
}

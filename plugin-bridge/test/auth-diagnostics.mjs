import fs from 'node:fs';

const flows=new Set(['join','relogin','reconnect']);
const stages=new Set(['connect','locked-inventory','locked-commands','locked-position','locked-movement',
    'locked-item','locked-chat','locked-isolation','register','login','registration-notice','unlocked-command',
    'restore-inventory','unlocked-actions','session-isolation','change-password','logout','balance','disconnect']);

// Only these values may cross the diagnostic boundary. Never serialize a client,
// an exception, a command, a message, a path or the underlying attempt object.
function snapshot({flow,stage,client,session,from,started,entered},restart,open,now) {
    if(!flows.has(flow)||!stages.has(stage)||(client!==1&&client!==2))return null;
    if(![session.text,session.positions,session.slots].every(Array.isArray))return null;
    const replies=session.text.slice(from);
    return {flow,stage,client,restart:restart===true,
        elapsedMs:Math.floor(now-started),stageElapsedMs:Math.floor(now-entered),
        loginNotice:replies.some(line=>/Successful login!/i.test(line)),
        registrationNotice:replies.some(line=>/Successfully registered/i.test(line)),
        sessionActive:open===true&&Boolean(session.bot)&&!session.done&&!session.leaving,
        replies:replies.length,positions:session.positions.length,slots:session.slots.length};
}

// The single- and two-player scenarios authenticate one client at a time.
export function authDiagnostics(filename,restart,emit=line=>console.error(line)) {
    let attempt,recorded=false;
    return {
        get active(){return Boolean(attempt)},
        begin(flow,client,session) {
            const started=performance.now();
            attempt={flow,client,session,started,entered:started,stage:'connect',from:session.text.length};
        },
        step(stage) {
            attempt.stage=stage;
            attempt.entered=performance.now();
            if(stage==='register'||stage==='login')attempt.from=attempt.session.text.length;
        },
        finish(){attempt=undefined},
        fail(open) {
            if(!attempt||recorded)return;
            recorded=true;
            try {
                const row=snapshot(attempt,restart,open,performance.now());
                if(!row)return;
                const line=JSON.stringify(row);
                try {fs.writeFileSync(filename,line+'\n',{flag:'wx'})}
                catch(error) {if(error.code!=='EEXIST')emit('AUTH_FAILURE '+line)}
            } catch {
                // A diagnostic failure must not replace the original test exception.
            }
        }
    };
}

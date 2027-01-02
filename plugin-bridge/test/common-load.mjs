// Synthetic clients and temporary AuthMe accounts in a loopback-only fixture.
// The first pass creates accounts. The second uses the saved database and balances.
import assert from 'node:assert/strict';
import {setTimeout as delay} from 'node:timers/promises';
import {parseHealth,verifyHealth} from '../../test/integration/tick-health.mjs';

export const population=24;
export const crowdNames=Array.from({length:population},(_,i)=>'SoilLoad'+String(i+1).padStart(2,'0'));
const rounds=6;
export function verifyCrowd(result,restart) {
    const {sessions,transfers,commands,authentication,windows,balancesVerified,
        messagesReceived,movementChecks,liveClients,joinHealth}=result;
    assert.deepEqual(result,{restart,sessions,transfers,commands,authentication,windows,balancesVerified,
        messagesReceived,movementChecks,liveClients,joinHealth});
    for(const array of [commands,authentication,windows,joinHealth])assert.ok(Array.isArray(array));
    assert.equal(result.sessions,population);
    assert.equal(result.transfers,restart?0:population/2);
    assert.equal(result.commands.length,population*rounds*3);
    assert.equal(result.authentication.length,population);
    for(const n of [...result.commands,...result.authentication])assert.ok(Number.isSafeInteger(n)&&n>0&&n<=30000);
    assert.equal(result.windows.length,rounds);
    assert.equal(result.balancesVerified,population);
    for(const entry of result.windows) {
        const {ticks,rows}=entry;
        assert.deepEqual(entry,{ticks,rows});
        assert.ok(Number.isSafeInteger(ticks)&&ticks>=105&&ticks<1800);
        verifyHealth(rows,100);
    }
    assert.equal(result.messagesReceived,rounds*population);
    assert.equal(result.movementChecks,population*rounds);
    assert.equal(result.liveClients,population);
    verifyHealth(result.joinHealth,100);
    return result;
}
export function quantiles(values) {
    const sorted=[...values].sort((a,b)=>a-b);
    return [0.5,0.95,1].map(q=>sorted[Math.ceil(q*sorted.length)-1]);
}

export async function exerciseCrowd(ctx) {
    const {connect,disconnect,say,wait,output,secrets,reply,check,restart}=ctx;
    let seq=0;
    const current=[],commands=[],authentication=[],windows=[],balances=[];
    async function barrier(...lines) {
        const marker='SoilLabSync'+(++seq)+'End';
        const head=output().length;
        for(const line of lines)say(line);
        say('say '+marker);
        await wait(()=>output().indexOf('[Server] '+marker,head)>=0,'server barrier',30000);
        return output().slice(head);
    }
    async function tick() {
        const match=(await barrier('time query gametime')).match(/The time is (\d+)/);
        assert.ok(match);
        return Number(match[1]);
    }
    async function timed(c,cmd,pattern,results,label) {
        const cursor=c.text.length,start=performance.now();
        c.bot.chat('/'+cmd);
        const index=()=>c.text.findIndex((text,i)=>i>=cursor&&pattern.test(text));
        try {await wait(()=>index()>=0,label,30000)}
        catch(e) {
            // Client.text contains only sanitized messages. Do not log chat commands or account data.
            const replies=c.text.slice(cursor).filter(line=>!/[a-f0-9]{16,}|[0-9]+\.[0-9]+\.[0-9]+\.[0-9]+/i.test(line));
            console.error('Unmet',label,'last responses',replies.slice(-4).map(line=>line.slice(0,120)));
            throw e;
        }
        results.push(Math.max(1,Math.ceil(c.received[index()]-start)));
    }
    const balance=(c,n,results)=>timed(c,'balance',new RegExp('^Balance: \\$'+n+'(?:\\.00)?$'),results,'account balance');
    const finalBalance=i=>10+i+(i%2===0?-1:1);
    if(!restart) {
        for(const node of ['balance','ping','pay']) {
            const grant='essentials.'+node;
            const from=output().length;
            say('lp group default permission set '+grant+' true');
            await wait(()=>output().includes('Set '+grant+' to true',from),'group grant '+node);
        }
    }
    // Short waves respect AuthMe's default join interval and command delay.
    for(let start=0;start<population;start+=4) {
        const group=await Promise.all(crowdNames.slice(start,start+4).map(connect));
        current.push(...group);
        assert.ok(group.every(c=>c.slots.length>0&&c.slots.every(slot=>slot===null)));
        await Promise.all(group.map(c=>reply(c,'list',/must be authenticated/i,'locked client')));
        await Promise.all(group.map(async c=>{
            const secret=secrets.get(c.name);
            assert.ok(secret);
            await timed(c,(restart?'login ':'register '+secret+' ')+secret,/Successful login!/i,authentication,'AuthMe response');
            if(!restart)assert.ok(c.text.some(m=>/Successfully registered/i.test(m)));
        }));
        await delay(450);
        console.log('Authenticated',current.length,'of',population);
    }
    const phrase='There are '+population+' of a max of '+population+' players online';
    assert.ok((await barrier('list')).includes(phrase));
    const joinHealth=parseHealth(await barrier('regionforge health'),100);
    check('simultaneous-locked-then-authenticated-'+population);
    if(!restart) {
        await barrier(...current.map((c,i)=>'eco give '+c.name+' '+(10+i)));
        await Promise.all(current.map((c,i)=>balance(c,10+i,[])));
        await delay(1050);
        await Promise.all(current.filter((c,i)=>i%2===0).map((c,i)=>
            reply(c,'pay '+current[i*2+1].name+' 1',/1.*sent|sent.*1|paid.*1/i,'independent transfer')));
    }
    await Promise.all(current.map((c,i)=>balance(c,finalBalance(i),balances)));
    check(restart?'all-balances-restored':'distinct-transfer-pairs');
    const place=i=>({x:(i%6)*6+0.5,z:Math.floor(i/6)*6+0.5,y:-60});
    const before=current.map(c=>c.positions.length);
    await barrier(...current.map((c,i)=>'tp '+c.name+' '+place(i).x+' -60 '+place(i).z));
    await wait(()=>current.every((c,i)=>c.positions.length>before[i]),'spread clients');
    await delay(750);
    let previous=await tick();
    for(let phase=0;phase<rounds;phase++) {
        await Promise.all(current.map(c=>timed(c,'essentials:ping',/^Pong!/,commands,'ping response')));
        const marker='SoilWindow'+phase+'x';
        current[phase].bot.chat(marker);
        await wait(()=>current.every(c=>c.chat.includes(marker)),'one broadcast to every client');
        await delay(550);
        const delta=phase%2===0?1:0;
        for(const [i,c] of current.entries()) {
            const {x,y,z}=place(i);
            c.bot.write('position',{x:x+delta,y,z,onGround:true});
        }
        await delay(650);
        const verified=await barrier(...current.map(c=>'data get entity '+c.name+' Pos'));
        for(const [i,c] of current.entries()) {
            const {x,z}=place(i);
            assert.ok(verified.includes(c.name+' has the following entity data: ['+(x+delta)+'d, -60.0d, '+z+'d]'),
                'server-side position '+i);
            assert.equal(c.chat.filter(m=>m===marker).length,1);
        }
        await Promise.all(current.map((c,i)=>balance(c,finalBalance(i),commands)));
        await delay(1150);
        await Promise.all(current.map(c=>timed(c,'essentials:ping',/^Pong!/,commands,'second ping response')));
        let now=await tick();
        const deadline=performance.now()+90000;
        while(now-previous<105) {
            assert.ok(performance.now()<deadline,'server tick timeout');
            await delay(Math.min(4000,Math.max(100,(105-now+previous)*50)));
            now=await tick();
        }
        const rows=parseHealth(await barrier('regionforge health'),100);
        windows.push({ticks:now-previous,rows});
        previous=now;
        console.log('Window',phase+1,'TPS',rows[0].tps,'work p95',rows[0].workP95);
    }
    assert.ok((await barrier('list')).includes(phrase));
    const liveClients=current.filter(c=>!c.done && c.keeps>0 && c.chunks>0).length;
    check('all-connected-command-movement-chat');
    for(let i=0;i<current.length;i+=4) await Promise.all(current.slice(i,i+4).map(disconnect));
    const result={restart,sessions:current.length,authentication,commands,joinHealth,windows,liveClients,
        transfers:restart?0:population/2,balancesVerified:balances.length,
        messagesReceived:population*windows.length,movementChecks:population*windows.length};
    console.log('Latency p50/p95/max ms, authentication',quantiles(authentication),'commands',quantiles(commands));
    return verifyCrowd(result,restart);
}

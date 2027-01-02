import assert from 'node:assert/strict';

function stages(initial) {
    // Both multi-setter steps change the total even on an already played save.
    const seed={level:7,total:initial.total===431?432:431,bar:0.25};
    const progress={...seed,bar:Math.fround(13/37)};
    const level={...progress,level:19};
    const total={...level,total:initial.total===991?992:991};
    const one={...total,bar:1};
    return [['seed',seed],['progress',progress],['level',level],['total',total],
        ['zero',{...total,bar:0}],['one',one],['invalid',one],['restore',initial]];
}

function state(level,total,bar) {
    for (const n of [level,total]) assert.ok(Number.isInteger(n) && n>=0 && n<=0x7fffffff);
    assert.ok(bar>=0 && bar<=1 && Math.fround(bar)===bar,'invalid experience progress');
    return {level,total,bar};
}

function witnesses(log) {
    return [...log.matchAll(/^INFO: WITNESS experience ([^\r\n]+)\r?\n/gm)].map(m=>{
        const fields=/^([a-z]+) (\d+) (\d+) (-?\d+\.\d+(?:E[+-]?\d+)?)$/.exec(m[1]);
        assert.ok(fields,'invalid Bukkit experience witness '+m[1]);
        const [,action,level,total,bar]=fields;
        return {action,bukkit:state(Number(level),Number(total),Math.fround(Number(bar)))};
    });
}

export function verifyExperience(proof,log) {
    const {level,total,bar}=proof.initial;
    const initial=state(level,total,bar);
    const plan=stages(initial);
    assert.deepEqual(witnesses(log+'\n'),plan.map(([action,bukkit])=>({action,bukkit})));
    assert.deepEqual(proof,{initial,steps:plan.map(([action,nbt])=>({
        action,nbt,packets:action==='invalid'?[]:[nbt]
    }))});
}

// Invoke only after the initial permissions/command-tree checks on the native bridge fixture.
export async function exerciseExperience({bot,say,send,until,chat,log}) {
    const wait=(fn,what)=>until(fn,'Bukkit experience '+what,10000,false);
    const packets=[];
    const observe=({level,totalExperience,experienceBar})=>
        packets.push({level,total:totalExperience,bar:experienceBar});
    async function read(field) {
        const from=log().length;
        say('data get entity SoilTester '+field);
        let match;
        // A stdout chunk can end partway through a number. Wait for the complete native reply.
        await wait(()=>{
            const text=log().slice(from).replace(/§.|\x1b\[[0-9;]*m/g,'');
            return match=/SoilTester has the following entity data: ([^\r\n]+)\r?\n/.exec(text);
        },field);
        const value=match[1].trim();
        if (field==='XpP') {
            assert.match(value,/^-?\d+(?:\.\d+)?(?:[Ee][+-]?\d+)?f$/);
            return Math.fround(Number(value.slice(0,-1)));
        }
        assert.match(value,/^\d+$/);
        return Number(value);
    }
    const snapshot=async()=>state(await read('XpLevel'),await read('XpTotal'),await read('XpP'));
    const initial=await snapshot(),steps=[];
    async function step([action,expected]) {
        const start=chat.length;
        await send('soilhello xpcheck '+action);
        await wait(()=>chat.slice(start).some(m=>!m.overlay && m.text==='SoilXP settled '+action) &&
            witnesses(log()).some(w=>w.action===action),'settled '+action);
        const nbt=await snapshot();
        // Fence the client stream after the native queries, including when no packet is legal.
        const marker='SoilXP fence '+action;
        say('tellraw SoilTester '+JSON.stringify({text:marker}));
        await wait(()=>chat.slice(start).some(m=>!m.overlay && m.text===marker),'packet fence '+action);
        const received=packets.splice(0);
        assert.deepEqual(nbt,expected,action+' native NBT');
        assert.deepEqual(received,action==='invalid'?[]:[expected],action+' client experience packets');
        steps.push({action,nbt,packets:received});
    }
    const plan=stages(initial);
    bot.on('experience',observe);
    try {
        let failure;
        try { for (const entry of plan.slice(0,-1)) await step(entry); }
        catch (error) { failure=error; }
        try { await step(plan.at(-1)); }
        catch (error) {
            if (failure) throw new AggregateError([failure,error],'Experience probe and restoration both failed');
            throw error;
        }
        if (failure) throw failure;
    } finally {
        bot.removeListener('experience',observe);
    }
    const proof={initial,steps};
    verifyExperience(proof,log());
    return proof;
}

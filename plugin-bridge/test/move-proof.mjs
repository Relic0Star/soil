import assert from 'node:assert/strict';

const home={x:7.5,y:64,z:0.5,yaw:0,pitch:0};
const request={x:7.625,y:64,z:0.5,onGround:true};
const targets={cancel:home,redirect:{...home,x:7.375},turn:{...home,yaw:90},same:home};
const actions=Object.keys(targets);
const expected=['ready',...actions.flatMap(name=>['armed '+name,'seen '+name,'checked '+name]),'verified','cleanup'];
const events=log=>[...log.matchAll(/^INFO: WITNESS moveprobe ([^\r\n]+)\r?\n/gm)].map(m=>m[1]);
const failure=/AssertionError: Move probe [^\r\n]+/;
const packet=({teleportId,flags,x,y,z,yaw,pitch})=>({teleportId,flags,x,y,z,yaw,pitch});

function verifyRound(row,name,target,id) {
    assert.equal(row.name,name);
    assert.equal(row.packets.length,1,'move '+name+' expected one raw position packet, got '+row.packets.length);
    assert.deepEqual(row.packets[0],{teleportId:id,flags:0,...target},'move '+name+' correction');
    assert.deepEqual(row.arrivals,row.packets,'move '+name+' missing or stale confirmed arrival');
    if (Object.hasOwn(targets,name)) assert.deepEqual(row.request,request,'move '+name+' request');
    else assert.ok(!Object.hasOwn(row,'request'),'unexpected movement during '+name);
}

export function verifyMove(proof,log) {
    assert.doesNotMatch(log,failure);
    assert.deepEqual(events(log+'\n'),expected,'move callbacks in the server log');
    assert.deepEqual(proof.events,expected,'recorded move callbacks');
    assert.ok(!Object.hasOwn(proof,'failedAt') && !Object.hasOwn(proof,'firstFailure'));
    assert.ok(Number.isInteger(proof.initialId) && proof.initialId>0 && proof.initialId<=0x7fffffff-proof.rounds.length);
    assert.deepEqual(proof.origin,home,'wrong terrain return');
    const plan=[['setup',home],...actions.flatMap(name=>[[name+' start',home],[name,targets[name]]]),
        ['restore',proof.origin]];
    assert.equal(proof.rounds.length,plan.length);
    for (const [i,[name,target]] of plan.entries()) verifyRound(proof.rounds[i],name,target,proof.initialId+i+1);
    assert.equal(proof.restored,true);
}

export async function exerciseMove({bot,say,send,until,positions,log}) {
    const proof={rounds:[],restored:false},failures=[];
    const start=log().length;
    let row,from,armed=false,cleaning=false,stage='origin';
    // followTeleports owns every confirmation and delayed echo. A second correction
    // can replace its pending arrival, so keep the unfiltered wire history as well.
    const observe=p=>row.packets.push(packet(p));
    function collect() {
        if (row) row.arrivals=positions.slice(from).map(packet);
    }
    function wait(fn) {
        return until(()=>{
            const problem=!cleaning && log().slice(start).match(failure);
            if (problem) throw Error(problem[0]);
            return fn();
        },'move '+stage,12000,false);
    }
    async function command(action,line) {
        stage=line;
        const offset=log().length;
        await send('soilhello moveprobe '+action);
        await wait(()=>events(log().slice(offset)).includes(line));
    }
    async function round(name,target) {
        stage=name;
        collect();
        from=positions.length;
        const id=positions.at(-1).teleportId+1,offset=log().length;
        row={name,packets:[],arrivals:[]};
        proof.rounds.push(row);
        if (Object.hasOwn(targets,name)) {
            row.request={...request};
            bot.write('position',row.request);
            await wait(()=>events(log().slice(offset)).includes('seen '+name));
        } else {
            say('tp SoilTester 7.5 64 0.5 0 0');
        }
        await wait(()=>positions.length>from);
        collect();
        verifyRound(row,name,target,id);
    }
    function failed(error) {
        if (!failures.length) {
            proof.failedAt=stage;
            proof.firstFailure=error.message;
        }
        failures.push(error);
    }
    async function cleanup() {
        if (!armed) return;
        armed=false;
        try { await command('cleanup','cleanup'); }
        catch (error) { failed(error); }
    }
    try {
        const {teleportId,flags,...origin}=packet(positions.at(-1));
        assert.ok(flags===0 && Number.isInteger(teleportId) && teleportId>0,'absolute move probe origin');
        assert.deepEqual(origin,home,'movement probe requires the terrain return');
        proof.origin=origin;
        proof.initialId=teleportId;
        bot.on('position',observe);
        await round('setup',home);
        armed=true;
        await command('setup','ready');
        for (const name of actions) {
            await round(name+' start',home);
            await command(name,'armed '+name);
            await round(name,targets[name]);
            // This command follows the confirmation and stationary echo on the same connection.
            await command('check','checked '+name);
        }
        await command('verify','verified');
    } catch (error) { failed(error); }
    finally {
        cleaning=true;
        if (failures.length) await cleanup();
        try {
            if (proof.origin) {
                await round('restore',proof.origin);
                proof.restored=true;
            }
        } catch (error) { failed(error); }
        // On success verify has detached the probe. Fence the final echo with a same-connection command.
        await cleanup();
        bot.removeListener('position',observe);
        collect();
    }
    proof.events=events(log());
    try {
        if (failures.length>1) throw new AggregateError(failures,failures.map(String).join(', '),{cause:failures[0]});
        if (failures.length) throw failures[0];
        verifyMove(proof,log());
        return proof;
    } catch (error) {
        proof.failedAt??='verification';
        proof.firstFailure??=error.message;
        error.moveEvidence=proof;
        throw error;
    }
}

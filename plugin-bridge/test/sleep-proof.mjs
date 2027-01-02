import assert from 'node:assert/strict';

const stages=['ignored','awake','bed','waiting','dawn','restored'];
const events=log=>[...log.matchAll(/^INFO: WITNESS sleep ([^\r\n]+)\r?\n/gm)].map(m=>m[1]);
const spawn=log=>[...log.matchAll(/^\[\d\d:\d\d:\d\d\] \[Server thread\/INFO\] \[SoilCheck\/\]: SOIL_SLEEP_SPAWN_PRESERVED\r?$/gm)].length;
const steps=['pristine','ready','occupied','empty','restored'];
const floor=['24 63 8','25 63 8','24 63 9','25 63 9'];
const foot='24 64 8',head='25 64 8';
const clear=[...floor,foot,head,'24 64 9','25 64 9','24 65 8','25 65 8','24 65 9','25 65 9']
    .map(p=>'if block '+p+' air').join(' ');
const bed=occupied=>'if block '+foot+' red_bed[part=foot,facing=east,occupied='+occupied+'] '+
    'if block '+head+' red_bed[part=head,facing=east,occupied='+occupied+']';
const noItems='positioned 25 64 9 unless entity @e[type=minecraft:item,distance=..4]';
const cleanPlayer='if entity @a[name=SoilAudience,gamemode=creative] unless data entity SoilAudience SpawnX '+
    'unless data entity SoilAudience Inventory[0]';

export function verifySleep(proof,log) {
    const seen=events(log);
    assert.deepEqual(seen.map(s=>s.split(' ')[0]),stages);
    for (const i of [0,2,5]) assert.equal(seen[i],stages[i]);
    for (const i of [1,3,4]) assert.match(seen[i],/^[a-z]+ \d+$/);
    const ticks=i=>Number(seen[i].split(' ')[1]);
    assert.ok(ticks(1)>=100 && ticks(3)>=100 && ticks(4)<100);
    assert.equal(spawn(log),1);
    assert.ok(['true','false'].includes(proof.weatherCycle));
    assert.deepEqual(proof,{events:seen,checks:steps,weatherCycle:proof.weatherCycle,
        threshold:100,spawnPreserved:true,realSleepers:1});
}

// SoilAudience has an independent connection and no previous use-item packets.
// Preserve its spawn, inventory, game mode and original position across the test.
export async function exerciseSleep({peer,say,send,until,chat,log}) {
    const checks=[];
    const wait=(fn,what)=>until(fn,'sleep '+what,18000,false);
    async function rule(name) {
        const start=log().length;
        const result=()=>log().slice(start).match(new RegExp('Gamerule '+name+' is currently set to: (true|false|[0-9]+)\\r?\\n'));
        say('gamerule '+name);
        await wait(result,'query '+name);
        return result()[1];
    }
    async function fence(label,conditions) {
        const start=chat.length,text='SoilSleep '+label;
        say('execute '+cleanPlayer+' '+conditions+' '+noItems+' run tellraw SoilTester '+JSON.stringify({text}));
        await wait(()=>chat.slice(start).some(m=>!m.overlay&&m.text===text),label);
        checks.push(label);
    }
    async function stage(name) {
        const i=stages.indexOf(name);
        await wait(()=>events(log()).length>i,name);
        assert.deepEqual(events(log()).slice(0,i+1).map(s=>s.split(' ')[0]),stages.slice(0,i+1));
    }
    assert.equal(await rule('playersSleepingPercentage'),'100');
    assert.equal(await rule('doDaylightCycle'),'true');
    const weatherCycle=await rule('doWeatherCycle');
    assert.ok(['true','false'].includes(weatherCycle));
    await fence('pristine',clear);
    let started=false,completed=false;
    try {
        // Skipping a night must not reset the fixture's weather timers.
        if (weatherCycle==='true') say('gamerule doWeatherCycle false');
        assert.equal(await rule('doWeatherCycle'),'false');
        say('fill 24 63 8 25 63 9 stone keep');
        say('setblock '+foot+' red_bed[part=foot,facing=east] keep');
        say('setblock '+head+' red_bed[part=head,facing=east] keep');
        started=true;
        await send('soilhello sleepstart');
        await stage('ignored');
        say('tp SoilAudience 25.5 64 9.5');
        await fence('ready','positioned 25.5 64 9.5 if entity @a[name=SoilAudience,distance=..0.05] '+bed(false));
        await stage('awake');
        peer.write('block_place',{hand:0,location:{x:25,y:64,z:8},direction:1,cursorX:0.5,cursorY:0.5625,
            cursorZ:0.5,insideBlock:false,sequence:1});
        await stage('bed');
        await fence('occupied',bed(true));
        await stage('waiting');
        await stage('dawn');
        await fence('empty',bed(false));
        completed=true;
    } finally {
        try {
            if (started) await send('soilhello sleepend');
            if (completed) await stage('restored');
        } finally {
            // Only the verified empty footprint was touched. Removing one bed
            // half can remove the other half during a neighbour update.
            say('fill 24 64 8 25 64 8 air replace red_bed');
            say('fill 24 63 8 25 63 9 air replace stone');
            const drop='@e[type=minecraft:item,distance=..4,nbt={Item:{id:"minecraft:red_bed"}}]';
            say('execute positioned 25 64 9 if entity '+drop+' run kill '+drop);
            if (weatherCycle==='true') say('gamerule doWeatherCycle true');
        }
    }
    assert.equal(await rule('doWeatherCycle'),weatherCycle);
    await fence('restored',clear);
    const proof={events:events(log()),checks,weatherCycle,threshold:100,spawnPreserved:spawn(log())===1,realSleepers:1};
    verifySleep(proof,log());
    return proof;
}

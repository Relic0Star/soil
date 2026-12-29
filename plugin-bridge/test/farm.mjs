// Deterministic loaded-world workload for the isolated --farm test.
// No extra probe mod, forced chunks, or changes to the test player's authority.
import assert from 'node:assert/strict';

const cowsPerPen=24;
const position=(x,y,z)=>[x,y,z].join(' ');
export async function startFarm(count,barrier,layout='chests',floor=-60) {
    assert.ok(floor===-60||floor===300,'Unexpected test elevation');
    assert.ok(['chests','barrels','soak'].includes(layout),'Unknown farm layout');
    // A transfer can move one item every eight ticks. A full 27-slot
    // source keeps all chains active for the ten-minute movement trial.
    const stacks=layout==='soak'?27:5,amount=stacks*64;
    const inventory=Array.from({length:stacks},(_,i)=>
        '{Slot:'+i+'b,id:"minecraft:iron_ingot",Count:64b}').join(',');
    // Closed single barrels and plain items exercise the reviewed worker route.
    // Space both ends away from the floor and from the other transfer chains.
    const barrels=layout!=='chests',perArea=barrels?8:4,bottom=barrels?floor+5:floor;
    const container=barrels?'minecraft:barrel':'minecraft:chest';
    const areas=Math.ceil(count/4),census=[],machines=[],setup=['scoreboard objectives add soilfarm dummy'];
    for(let i=0;i<areas;i++) {
        const x=320*(i%3),z=320*Math.floor(i/3);
        const wall=(a,b,c,d)=>'fill '+position(x+a,floor,z+b)+' '+position(x+c,floor+1,z+d)+' minecraft:glass';
        setup.push(wall(-8,8,7,8),wall(-8,19,7,19),wall(-8,9,-8,18),wall(7,9,7,18));
        for(let k=0;k<cowsPerPen;k++) {
            const point=position(x-5.5+2*(k%6),floor,z+10.5+2*Math.floor(k/6));
            setup.push('summon minecraft:cow '+point+' {PersistenceRequired:1b,Tags:["soil_cows_'+i+'"]}');
        }
        census.push('execute store result score pen'+i+' soilfarm if entity @e[type=minecraft:cow,tag=soil_cows_'+i+']',
            'scoreboard players get pen'+i+' soilfarm');
        for(let k=0;k<perArea;k++) {
            const mx=x+3*(barrels?k-4:k),mz=z+5;
            const block=y=>position(mx,y,mz);
            machines.push({x:mx,z:mz,block});
            setup.push('setblock '+block(bottom)+' '+container,
                'setblock '+block(bottom+1)+' minecraft:hopper[facing=down]',
                'setblock '+block(bottom+2)+' '+container+'{Items:['+inventory+']}');
        }
    }
    function population(log) {
        for(let i=0;i<areas;i++)
            assert.ok(log.includes('pen'+i+' has '+cowsPerPen+' [soilfarm]'),'cow count in pen '+i);
        return areas*cowsPerPen;
    }
    const started=await barrier(...setup,...census);
    const cows=population(started);
    assert.equal((started.match(/Summoned new /g)||[]).length,cows);
    return async function finish() {
        // Lock all funnels before reading their three inventories. Console
        // commands may otherwise straddle a tick and double-count a transfer.
        const locks=machines.map(m=>'setblock '+position(m.x+1,bottom+1,m.z)+' minecraft:redstone_block');
        await barrier(...locks);
        const queries=machines.flatMap(({block},i)=>[
            'execute if block '+block(bottom+1)+' minecraft:hopper[enabled=false] run say SOIL_LOCKED_'+i+'_OK',
            ...[bottom,bottom+1,bottom+2].map(y=>'data get block '+block(y)+' Items')]);
        const log=await barrier(...census,...queries);
        assert.equal(population(log),cows);
        const totals=new Map();
        for(const m of log.matchAll(/(?:^|\s)(?:Block )?(-?\d+), (-?\d+), (-?\d+) has the following block data: (\[.*\])/g)) {
            const name=position(m[1],m[2],m[3]);
            assert.ok(!totals.has(name),'duplicate block response');
            const items=[...m[4].matchAll(/\bid: "([^"]+)"/g)].map(s=>s[1]);
            const sizes=[...m[4].matchAll(/\bCount: (\d+)b/g)].map(s=>Number(s[1]));
            assert.equal(items.length,sizes.length);
            assert.ok(m[4]==='[]'||items.length>0);
            assert.ok(items.every(id=>id==='minecraft:iron_ingot'));
            assert.ok(sizes.every(n=>n>=1&&n<=64));
            totals.set(name,sizes.reduce((a,b)=>a+b,0));
        }
        assert.equal(totals.size,machines.length*3,'missing block inventories');
        const transferred=[];
        for(const [i,{block}] of machines.entries()) {
            assert.ok(log.includes('SOIL_LOCKED_'+i+'_OK'),'hopper lock '+i);
            const [out,hopper,source]=[bottom,bottom+1,bottom+2].map(y=>totals.get(block(y)));
            assert.ok(out>0,'inactive hopper '+i);
            assert.equal(out+hopper+source,amount,'item conservation for hopper '+i);
            transferred.push(out);
        }
        return {areas,cows,hoppers:machines.length,itemsBefore:amount*machines.length,
            itemsAfter:[...totals.values()].reduce((a,b)=>a+b,0),transferred};
    };
}

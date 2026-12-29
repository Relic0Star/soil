// Exercise inventory parsing without a server, including plain /data output.
import assert from 'node:assert/strict';
import {startFarm} from './farm.mjs';

function items(total) {
    const stacks=[];
    for(let slot=0;total>0;slot++,total-=64)
        stacks.push('{Slot: '+slot+'b, id: "minecraft:iron_ingot", Count: '+Math.min(total,64)+'b}');
    return '['+stacks.join(', ')+']';
}
async function replay(change=(s)=>s,prefix='',out=26) {
    let phase=0;
    const read=await startFarm(4,async (...commands)=>{
        const count='pen0 has 24 [soilfarm]';
        phase++;
        if(phase===1) {
            assert.equal(commands.filter(c=>c.startsWith('summon minecraft:cow ')).length,24);
            assert.equal(commands.filter(c=>c.includes('minecraft:hopper[facing=down]')).length,4);
            return 'Summoned new Cow\n'.repeat(24)+count;
        }
        if(phase===2) {
            assert.equal(commands.filter(c=>c.endsWith(' minecraft:redstone_block')).length,4);
            return '';
        }
        assert.equal(phase,3);
        assert.equal(commands.filter(c=>c.startsWith('data get block ')).length,12);
        const lines=[count];
        for(let k=0;k<4;k++) {
            lines.push('SOIL_LOCKED_'+k+'_OK');
            for (const [index,sum] of [out,1,319-out].entries())
                lines.push('[Server thread/INFO] [minecraft/MinecraftServer]: '+prefix+3*k+', '+(index-60)+
                    ', 5 has the following block data: '+items(sum));
        }
        return change(lines.join('\n'));
    });
    return read();
}
const result={areas:1,cows:24,hoppers:4,itemsBefore:1280,itemsAfter:1280,transferred:[26,26,26,26]};
for(const prefix of ['','Block ']) assert.deepEqual(await replay(undefined,prefix),result);
const cases=[
    s=>s.replace('Count: 26b','Count: 25b'),
    s=>s.replace('Count: 26b','Count: 27b'),
    s=>s.replace('iron_ingot','stone'),
    s=>s.replace('SOIL_LOCKED_3_OK','not locked'),
    s=>s.replace('has 24','has 23'),
    s=>s.replace('0, -59, 5','0, -60, 5'),
    s=>s.replace('0, -59, 5','0, -59, 6'),
    s=>s.replace('Count: 26b','Count: 0b'),
    s=>s.replace('Count: 64b','Count: 65b'),
    s=>s.replace('Count: 26b','malformed'),
    s=>s.split('\n').slice(0,-1).join('\n')
];
for (const corrupt of cases) await assert.rejects(()=>replay(corrupt),assert.AssertionError);
await assert.rejects(()=>replay(undefined,'',0),/inactive hopper/);
console.log('PASS two inventory layouts and',cases.length+1,'rejected farm reports');

// Exercise inventory parsing without a server, including plain /data output.
import assert from 'node:assert/strict';
import {startFarm} from './farm.mjs';

function items(total) {
    const stacks=[];
    for(let slot=0;total>0;slot++,total-=64)
        stacks.push('{Slot: '+slot+'b, id: "minecraft:iron_ingot", Count: '+Math.min(total,64)+'b}');
    return '['+stacks.join(', ')+']';
}
async function replay(change=(s)=>s,prefix='',out=26,layout='chests') {
    const barrels=layout!=='chests',n=barrels?8:4,capacity=layout==='soak'?1728:320;
    let phase=0;
    const read=await startFarm(4,async (...commands)=>{
        const count='pen0 has 24 [soilfarm]';
        phase++;
        if(phase===1) {
            assert.equal(commands.filter(c=>c.startsWith('summon minecraft:cow ')).length,24);
            assert.equal(commands.filter(c=>c.includes('minecraft:hopper[facing=down]')).length,n);
            assert.equal(commands.filter(c=>c.includes(barrels?'minecraft:barrel':'minecraft:chest')).length,2*n);
            const sources=commands.filter(c=>c.includes('{Items:['));
            assert.equal(sources.length,n);
            for(const line of sources) {
                assert.equal(line.match(/Count:64b/g)?.length,capacity/64);
                assert.ok(line.endsWith('{Slot:'+(capacity/64-1)+'b,id:"minecraft:iron_ingot",Count:64b}]}'));
            }
            return 'Summoned new Cow\n'.repeat(24)+count;
        }
        if(phase===2) {
            assert.equal(commands.filter(c=>c.endsWith(' minecraft:redstone_block')).length,n);
            return '';
        }
        assert.equal(phase,3);
        assert.equal(commands.filter(c=>c.startsWith('data get block ')).length,3*n);
        const lines=[count];
        for(let k=0;k<n;k++) {
            lines.push('SOIL_LOCKED_'+k+'_OK');
            for (const [index,sum] of [out,1,capacity-1-out].entries())
                lines.push('[Server thread/INFO] [minecraft/MinecraftServer]: '+prefix+3*(barrels?k-4:k)+', '+(index-(barrels?55:60))+
                    ', 5 has the following block data: '+items(sum));
        }
        return change(lines.join('\n'));
    },layout);
    return read();
}
const result={areas:1,cows:24,hoppers:4,itemsBefore:1280,itemsAfter:1280,transferred:[26,26,26,26]};
for(const prefix of ['','Block ']) assert.deepEqual(await replay(undefined,prefix),result);
const barrels={areas:1,cows:24,hoppers:8,itemsBefore:2560,itemsAfter:2560,transferred:Array(8).fill(26)};
for(const prefix of ['','Block ']) assert.deepEqual(await replay(undefined,prefix,26,'barrels'),barrels);
await assert.rejects(()=>replay(s=>s.replace('SOIL_LOCKED_7_OK','missing'),'',26,'barrels'),/hopper lock/);
await assert.rejects(()=>replay(undefined,'',26,'unknown'),/Unknown farm layout/);
const soak={...barrels,itemsBefore:13824,itemsAfter:13824,transferred:Array(8).fill(1600)};
for(const prefix of ['','Block ']) assert.deepEqual(await replay(undefined,prefix,1600,'soak'),soak);
await assert.rejects(()=>replay(s=>s.replace('Count: 63b','Count: 62b'),'',1600,'soak'),/item conservation/);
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
console.log('PASS chest and barrel inventories with both command formats and',cases.length+4,'rejected farm reports');

// Read one block from a simplified 1.20.1 Anvil chunk. Local entries do not
// straddle longs. NBT represents each signed long as two signed 32-bit halves.
import assert from 'node:assert/strict';

export function savedBlock(chunk,x,y,z) {
    assert.ok([x,y,z].every(Number.isSafeInteger));
    assert.equal(chunk?.Status,'minecraft:full');
    assert.equal(chunk.xPos,Math.floor(x/16));
    assert.equal(chunk.zPos,Math.floor(z/16));
    const sections=chunk.sections.filter(s=>s.Y===Math.floor(y/16));
    assert.equal(sections.length,1,'missing or duplicate section');
    const {palette,data}=sections[0].block_states;
    assert.ok(Array.isArray(palette)&&palette.length>=1&&palette.length<=4096);
    if(palette.length===1) {
        assert.equal(data,undefined);
        return palette[0];
    }
    const bits=Math.max(4,Math.ceil(Math.log2(palette.length))),per=Math.floor(64/bits);
    assert.ok(Array.isArray(data)&&data.length===Math.ceil(4096/per),'packed section length');
    const pos=((y&15)<<8)|((z&15)<<4)|(x&15);
    const word=data[Math.floor(pos/per)];
    assert.ok(Array.isArray(word)&&word.length===2&&word.every(n=>Number.isInteger(n)&&n===(n|0)));
    const packed=(BigInt(word[0]>>>0)<<32n)|BigInt(word[1]>>>0);
    const index=Number((packed>>BigInt((pos%per)*bits))&((1n<<BigInt(bits))-1n));
    assert.ok(index<palette.length,'invalid block index');
    return palette[index];
}

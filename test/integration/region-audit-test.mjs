import assert from 'node:assert/strict';
import fs from 'node:fs';
import {inspectRegions,occupied,checkPalette} from './region-audit.mjs';

function fixture(){
    const buf=Buffer.alloc(4*4096);
    for(let i=0;i<2;i++){
        buf.writeUInt32BE((i+2)*256+1,i*4);
        buf.writeUInt32BE(8,(2+i)*4096);
        buf[(2+i)*4096+4]=2;
    }
    return buf;
}
assert.deepEqual(occupied(fixture()),[0,1]);
assert.deepEqual(occupied(Buffer.alloc(0)),[]);
assert.deepEqual(occupied(Buffer.alloc(8192)),[]);
for(const edit of [
    b=>b.subarray(0,-1),b=>b.subarray(0,4096),
    b=>{b.writeUInt32BE(257,0)},b=>{b.writeUInt32BE(513,4)},
    b=>{b.writeUInt32BE(514,0)},b=>{b.writeUInt32BE(0,8192)},
    b=>{b.writeUInt32BE(4096,8192)},b=>{b[8196]=130},
    b=>{b[8196]=4},b=>{b[3]=0},b=>{b.writeUInt32BE(1,4)}
]){
    const b=fixture();
    assert.throws(()=>occupied(edit(b)??b),assert.AssertionError);
}
const packed=(n,bits)=>({palette:Array.from({length:n},(_,i)=>({Name:'test:block_'+i})),
    data:Array.from({length:Math.ceil(4096/Math.floor(64/bits))},()=>[0,0])});
checkPalette({palette:[{Name:'minecraft:air'}]},false);
checkPalette({palette:['minecraft:plains']},true);
for(const [n,bits] of [[2,4],[16,4],[17,5],[32,5],[33,6],[100,7],[300,9]]){
    const p=packed(n,bits);
    checkPalette(p,false);
    p.data[0][1]=n-1;
    checkPalette(p,false);
    if(n<(1<<bits)){
        p.data[0][1]=n;
        assert.throws(()=>checkPalette(p,false),assert.AssertionError);
        p.data[0][1]=0;
        const at=bits* Math.floor(32/bits);
        p.data[0][1]=(n<<at)|0;
        p.data[0][0]=n>>>(32-at);
        assert.throws(()=>checkPalette(p,false),assert.AssertionError);
    }
}
for(const edit of [
    p=>p.palette.pop(),p=>p.palette[0].Name=1,p=>p.data.pop(),p=>p.data[0]=[0],
    p=>p.data[0]=[0,1.5],p=>p.data[0]=[2147483648,0],p=>p.data[0]=[-1,-1]
]){
    const p=packed(17,5);
    edit(p);
    assert.throws(()=>checkPalette(p,false),assert.AssertionError);
}
const [root,world]=process.argv.slice(2);
if(root){
    const proof=inspectRegions(fs.realpathSync(root),world);
    assert.ok(proof.regions>0&&proof.full>0&&proof.chunks>=proof.full&&proof.sections>=24*proof.full);
    console.log('PASS persisted regions',JSON.stringify(proof));
}
console.log('PASS Anvil allocation, overlap, truncation, block/biome palettes and packed index bounds');

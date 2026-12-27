// Reopen on each policy. Flat terrain, positive and negative coordinates,
// locally indexed sections, a large palette, waterlogging and enclosed lava.
import assert from 'node:assert/strict';
import {lab,nums} from './lab.mjs';
import {auditHeights} from './heightmaps.mjs';
const [root,profile,mode='auto',option]=process.argv.slice(2);
assert.ok(option===undefined || ['--vanilla-heights','--no-prepare','--direct-read'].includes(option)&&mode==='auto');
const heights=option!=='--vanilla-heights' && (mode==='auto'||mode==='disabled');
const prepare=mode==='auto' && !['--no-prepare','--direct-read'].includes(option);
assert.ok(['auto','guard','disabled','baseline'].includes(mode));
const {session,save,results}=lab(root,profile,mode,'palette');
const sites=[[-384,-384],[384,-384],[-384,384],[384,384]];
const colors='white orange magenta light_blue yellow lime pink gray light_gray cyan purple blue brown green red black'.split(' ');
const blocks=['wool','terracotta','concrete','stained_glass','glazed_terracotta'].flatMap(type=>colors.map(color=>color+'_'+type));
const place=[],checks=[],columns=[];
for(const [x,z] of sites) {
    for(let i=0;i<4;i++) {
        const a=x+(i&1)*16+1, b=z+(i>>1)*16+1;
        place.push('fill '+a+' -16 '+b+' '+a+' 255 '+b+' stone');
        for(let y=-16;y<=255;y+=16)columns.push([a,y,b,'stone']);
    }
    for(let k=0;k<blocks.length;k++){
        const item=[x+3+k%10,80,z+3+Math.floor(k/10),blocks[k]];
        place.push('setblock '+item.join(' '));checks.push(item);
    }
    for(const [i,id] of ['oak_slab[type=bottom,waterlogged=true]','lava[level=0]'].entries()){
        const a=x+5+5*i,b=z+6;
        place.push('fill '+[a-1,159,b-1,a+1,161,b+1,'stone'].join(' '),
                   'setblock '+[a,160,b,id].join(' '));
        checks.push([a,160,b,id]);
    }
}
checks.push(...columns);
assert.equal(checks.length,600);
const verify=[];
for(let j=0;j<checks.length;j+=12){
    verify.push('execute '+checks.slice(j,j+12).map(p=>'if block '+p.join(' ')).join(' ')+' run say RF_PALETTE_'+j);
}
const status=async(batch,on,height)=>{
    const raw=await batch('regionforge status');
    assert.ok(raw.includes('paletteCounts='+on+' ')&&raw.includes('paletteHealthy=true '));
    assert.ok(raw.includes('storedHeights='+height+' ')&&raw.includes('heightHealthy=true '));
    assert.ok(raw.includes('preparedCounts='+(prepare&&on)+' ')&&raw.includes('preparedHealthy=true '));
    const n=nums(raw);
    const values=Object.fromEntries(['paletteChecked','paletteFast','paletteFallback','paletteKeys'].map(k=>[k,n[k]]));
    for(const n of Object.values(values))assert.ok(Number.isSafeInteger(n)&&n>=0);
    assert.equal(n.errors+n.clockErrors+n.decodeErrors,0);
    if(!on&&mode!=='auto')assert.ok(Object.values(values).every(n=>n===0));
    for(const k of ['heightSkips','heightRequests','heightAirChecked','heightAir']){
        assert.ok(Number.isSafeInteger(n[k]) && n[k]>=0);
        if(!heights)assert.equal(n[k],0);
        values[k]=n[k];
    }
    for(const key of ['preparedPeak','preparedChecked','preparedOffered','preparedMatches','preparedUsed','preparedMisses','preparedErrors']){
        const value=n[key];
        assert.ok(Number.isSafeInteger(value)&&value>=0,key);
        if(!prepare||key==='preparedErrors')assert.equal(value,0,key);
        values[key]=value;
    }
    return values;
};
for(let round=0;round<2;round++){
    await session(async({batch,until,n})=>{
        assert.equal(round,n);
        const all=sites.flatMap(([x,z])=>[0,16].flatMap(i=>[0,16].map(j=>
            'execute if loaded '+[x+i,80,z+j].join(' ')+' run say RF_READY')));
        // Engine startup follows the initial Forge spawn-ticket load. Acquire
        // these tickets only after the console is ready on each JVM.
        const tickets=op=>sites.map(([x,z])=>'forceload '+op+' '+[x,z,x+31,z+31].join(' '));
        await batch(tickets('add'));
        await until(all,s=>(s.match(/\[Server\] RF_READY/g)||[]).length===16);
        if(!n)for(let i=0;i<place.length;i+=48)await batch(place.slice(i,i+48));
        const out=await batch(verify);
        const marks=Array.from(out.matchAll(/\[Server\] RF_PALETTE_(\d+)/g),m=>+m[1]).sort((a,b)=>a-b);
        assert.deepEqual(marks,verify.map((_,i)=>i*12));
        // Mark all 16 test chunks dirty without changing their final height.
        // Verify that the recomputed maps survive the next disk write.
        if(n){
            const toggle=[];
            for(const [x,z] of sites)for(const i of [0,16])for(const j of [0,16]){
                for(const id of ['stone','air'])toggle.push('setblock '+[x+i+13,200,z+j+13,id].join(' '));
            }
            await batch(toggle);
        }
        const row={reload:n===1,columns:columns.length,wide:blocks.length*sites.length,fluids:8,positions:checks.length};
        if(mode!=='baseline'){
            Object.assign(row,await status(batch,mode==='auto',heights));
            if(heights&&n)assert.ok(row.heightSkips>=8 && row.heightRequests>=8 &&
                row.heightAirChecked===128 && row.heightAir>0,JSON.stringify(row));
            if(mode==='auto'){
                if(n)assert.ok(row.paletteChecked===128&&row.paletteFast>=64&&row.paletteFallback>=4);
                if(n&&prepare)assert.ok(row.preparedPeak>0&&row.preparedPeak<=4&&row.preparedChecked===128&&row.preparedOffered>0&&row.preparedUsed>=64&&
                    row.preparedMatches>=row.preparedUsed+128&&row.preparedUsed<=row.paletteFast,JSON.stringify(row));
                assert.ok(row.paletteKeys>=row.paletteFast&&row.paletteKeys<=64*row.paletteFast);
                for(const next of ['safe','off','auto']){
                    await batch('regionforge '+next);
                    await status(batch,next==='auto',heights&&next==='auto');
                }
            }
        }
        await batch(tickets('remove'));
        console.log('palette',JSON.stringify(row));
        return row;
    });
    auditHeights(root,results,sites);
}
save();

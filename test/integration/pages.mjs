// Read two whole sections repeatedly and compare through vanilla commands.
// The same local coordinates exercise different dimensions of two palettes.
import assert from 'node:assert/strict';
import {lab,nums} from './lab.mjs';
const [dir,profile,mode='auto',...flags]=process.argv.slice(2);
const pressure=flags.includes('--pressure'),fifo=flags.includes('--fifo');
const expanded=flags.includes('--expanded'),limit=expanded?2048:512;
assert.deepEqual(flags,pressure?['--pressure',...(fifo?['--fifo']:expanded?['--expanded']:[])]:[]);
if(pressure)assert.equal(mode,'auto');
assert.ok(['guard','disabled','baseline','auto'].includes(mode));
const {session,save,results}=lab(dir,profile,mode,'pages');
const a=-384,b=384;
const xyz=(n,x=0,y=0,z=0)=>[n+x,96+y,n+z].join(' ');
const box=n=>xyz(n)+' '+xyz(n,15,15,15);
const cell=n=>xyz(n,6,6,6),near=n=>xyz(n,7,6,6);
const set=(n,id)=>'setblock '+cell(n)+' '+id;
const compare=(equal,id)=>'execute '+(equal?'if':'unless')+' blocks '+box(a)+' '+xyz(b)+' all run say RF_PAGE_'+id;
const check=(n,id,tag)=>'execute if block '+cell(n)+' '+id+' run say RF_PAGE_'+tag;
const blocks=['red','black','green','lime','yellow','orange','blue','magenta','pink','white','cyan','gray','purple','brown','light_blue','light_gray']
    .flatMap(c=>[c+'_wool',c+'_stained_glass']);
const loaded='execute if loaded '+cell(a)+' if loaded '+cell(b)+' run say RF_PAGE_READY';
const found=(out,token)=>out.includes('[Server] RF_PAGE_'+token);
const refresh=['forceload add '+a+' '+a,'forceload add '+b+' '+b];
const verify=[check(a,'oak_slab[type=top,waterlogged=true]','A'),check(b,'oak_slab[type=top,waterlogged=true]','B'),compare(true,'SAME')];
await session(async({batch,until})=>{
    const pageStatus=async enabled=>{
        if(mode==='baseline')return [0,0,0];
        const out=await batch('regionforge status'),s=nums(out);
        assert.ok(out.includes('blockPages='+enabled),'unexpected page policy');
        assert.equal(s.blockPageLimit,limit);
        assert.ok(out.includes('blockPageExpanded='+(enabled&&expanded)));
        assert.ok(out.includes('blockPageProtected='+(enabled&&!fifo)),'unexpected retention policy');
        assert.ok(Number.isSafeInteger(s.blockPageSaved)&&s.blockPageSaved>=0);
        if(fifo||mode!=='auto')assert.equal(s.blockPageSaved,0);
        const values=[s.blockPageCreated,s.blockPageLive,s.blockPageReused];
        assert.ok(values.every(x=>Number.isSafeInteger(x)&&x>=0));
        assert.ok(values[0]>=values[1]&&values[1]>=values[2]&&values[1]<=limit);
        if(!enabled)assert.deepEqual(values.slice(1),[0,0]);
        return values;
    };
    await batch(refresh);
    await until(loaded,s=>found(s,'READY'));
    await batch([a,b].map(n=>'fill '+box(n)+' stone'));
    let load;
    if(pressure){
        // Touch 640 different, non-empty block sections. The two reference
        // sections are read in every batch. Compare every block in vanilla.
        const columns=Array.from({length:40},(_,i)=>[800+(i%8)*16,800+Math.floor(i/8)*16]);
        const corner='800 800 912 864';
        await batch('forceload add '+corner);
        await until(columns.map(([x,z],i)=>'execute if loaded '+x+' 160 '+z+' run say RF_PAGE_IN_'+i+'_'),
            out=>columns.every((_,i)=>found(out,'IN_'+i+'_')));
        await batch(columns.map(([x,z])=>'fill '+x+' 32 '+z+' '+x+' 287 '+z+' stone'));
        const counter=async()=>{
            const x=nums(await batch('regionforge status'));
            return [x.blockPageCreated,x.blockPageEvicted,x.blockPageSaved,x.blockPageLive];
        };
        // Invalidate any previous warm entries before confirming admission.
        await batch(['regionforge safe','regionforge auto']);
        await batch([compare(true,'BOOT'),compare(true,'HOT')]);
        const start=await counter();
        let scanned=0;
        for(const [x,z]of columns){
            const sweep=Array.from({length:16},(_,i)=>{
                const y=32+i*16,xyz=[x,y,z].join(' ');
                return 'execute if blocks '+xyz+' '+[x+15,y+15,z+15].join(' ')+' '+xyz+' all run say RF_PAGE_PROBE_'+i+'_';
            });
            const log=await batch([compare(true,'KEEP'),...sweep]);
            assert.ok(found(log,'KEEP')&&sweep.every((_,i)=>found(log,'PROBE_'+i+'_')));
            scanned+=sweep.length;
        }
        const end=await counter();
        load={scanned,fifo,limit,start,end};
        console.log('pressure',JSON.stringify(load));
        assert.ok(end[0]-start[0]>=512&&end[3]<=limit);
        if(expanded)assert.ok(end[3]>512,'large cache never exceeded the normal bound');
        else {
            assert.ok(end[1]>start[1]);
            if(fifo)assert.equal(end[2],0);else assert.ok(end[2]>start[2]);
        }
        await batch(['forceload remove '+corner,'regionforge safe','regionforge auto']);
    }
    const phases=[];
    for(const phase of mode==='auto'?['auto','safe','off','auto']:[mode]){
        if(mode==='auto')await batch('regionforge '+phase);
        const on=phase==='auto';
        const before=await pageStatus(on);
        const warm=await batch(Array.from({length:3},(_,i)=>compare(true,'WARM_'+i)));
        for(let i=0;i<3;i++)assert.ok(found(warm,'WARM_'+i));
        const stats=await pageStatus(on);
        if(on)assert.ok(stats[2]>=2,'cache not exercised after a full section read');
        const work=blocks.flatMap((id,i)=>[set(a,id),check(a,id,'NEW_'+i),compare(false,'DIFF_'+i),set(b,id),compare(true,'MATCH_'+i)]);
        const replay=await batch(work);
        for(let i=0;i<blocks.length;i++)for(const k of ['NEW_','DIFF_','MATCH_'])assert.ok(found(replay,k+i),'incorrect palette entry '+phase+' '+k+i);
        const after=await pageStatus(on);
        if(!on)assert.equal(after[0],before[0]);
        phases.push({phase,before,stats,after,mutations:blocks.length*2});
    }
    await batch([set(a,'water'),set(b,'water'),compare(true,'WATER'),
        'setblock '+near(a)+' lava','setblock '+near(b)+' lava']);
    await until([a,b].map((n,i)=>'execute if block '+near(n)+' obsidian run say RF_PAGE_FLOW_'+i),s=>found(s,'FLOW_0')&&found(s,'FLOW_1'));
    await batch([set(a,'oak_slab[type=top,waterlogged=true]'),set(b,'oak_slab[type=top,waterlogged=true]')]);
    await until(verify,s=>['A','B','SAME'].every(k=>found(s,k)));
    await batch(['save-all flush','forceload remove '+a+' '+a]);
    await until('execute unless loaded '+cell(a)+' run say RF_PAGE_GONE',s=>found(s,'GONE'),40000);
    await batch(refresh[0]);await until(loaded,s=>found(s,'READY'));
    await until(verify,s=>['A','B','SAME'].every(k=>found(s,k)));
    console.log(JSON.stringify(phases));
    return {phases,load,reloaded:true,obsidian:2,waterlogged:2};
});
await session(async({batch,until})=>{
    await until(loaded,s=>found(s,'READY'));
    await until(verify,s=>['A','B','SAME'].every(k=>found(s,k)));
    await batch([set(a,'iron_block'),set(b,'iron_block')]);
    const out=await batch([check(a,'iron_block','REOPEN'),compare(true,'AFTER')]);
    assert.ok(found(out,'REOPEN')&&found(out,'AFTER'));
    return {reopened:true,updated:true};
});
save();

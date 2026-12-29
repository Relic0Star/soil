// Real checkpoints, independent of the world's daylight clock. On boot #2
// saving is disabled across the same request interval. Examine closed Anvil
// files on both boots as well as the live server's view after reopening.
import assert from 'node:assert/strict';
import fs from 'node:fs';
import {lab,nums} from './lab.mjs';
import {openTestSave} from './anvil.mjs';

const [folder,profile,mode='auto']=process.argv.slice(2);
assert.ok(['auto','disabled','guard'].includes(mode));
const root=fs.realpathSync(folder);
const {session,results,save}=lab(root,profile,mode,'autosave');
assert.ok(results.mods.includes('regionforge-1.20.1-0.5.9.jar'));
assert.equal(results.mods.length>1,mode==='guard');
if(mode==='disabled')assert.ok(results.policy.includes('paced-autosave=false'));
const active=mode==='auto';
const sites=Array.from({length:64},(_,i)=>[(i%8-4)*16,((i>>3)-4)*16]);
const query=sites.map(([x,z],i)=>'execute if loaded '+x+' 64 '+z+' run say SOIL_LOADED_'+i+'_OK');
const finalBlocks=['gold_block','diamond_block'];
for(let pass=0;pass<2;pass++){
    await session(async({batch,until,n})=>{
        const status=async(enabled,paused)=>{
            const output=await batch('regionforge autosave');
            assert.ok(output.includes('autosave active='+enabled+' paused='+paused+' '),output.slice(-540));
            const v=nums(output);
            assert.equal(v.saveErrors,0);
            assert.ok(v.savePeak<=3&&v.saveWrites<=v.saveChecks&&v.saveChecks<=48*(v.saveTick+2));
            return v;
        };
        if(active)for(const setting of ['safe','off','auto']){
            await batch('regionforge '+setting);
            await status(setting==='auto',false);
        }
        await batch(['forceload add -64 -64 63 63','save-off']);
        await until(query,out=>sites.every((_,i)=>out.includes('[Server] SOIL_LOADED_'+i+'_OK')));
        const before=await status(active,true);
        assert.equal(before.saveScans,0);
        assert.ok(before.saveTick<360);
        if(n){
            const verify=sites.map(([x,z],i)=>'execute if block '+x+' 64 '+z+' gold_block run say SOIL_GOLD_'+i+'_OK');
            const output=await batch(verify);
            for(let i=0;i<sites.length;i++)assert.ok(output.includes('[Server] SOIL_GOLD_'+i+'_OK'));
        }
        const set=type=>sites.map(([x,z])=>'setblock '+x+' 64 '+z+' '+type);
        await until('regionforge autosave',out=>nums(out).saveTick>=370,60000);
        // Keep a real backlog until the start of the sweep. With spare time
        // vanilla otherwise drains these edits and sets a 10 s cooldown.
        await batch(set('stone'));
        if(!n){
            let waiting;
            do { waiting=await status(active,true); } while(waiting.saveTick<398);
            assert.ok(waiting.saveTick<400);
            await batch('save-on');
        }
        let frame;
        for(let i=0;i<160;i++){
            await batch(set(i%2?'blue_wool':'red_wool'));
            frame=await status(active,!!n);
            if(frame.saveTick>=470)break;
        }
        assert.ok(frame.saveTick>=470);
        if(active&&!n){
            assert.equal(frame.saveScans,1);
            assert.ok(frame.saveWrites>0 && frame.savePeak>0,JSON.stringify(frame));
        }else assert.equal(frame.saveWrites+frame.saveScans+frame.saveChecks+frame.savePending,0);
        if(n)await batch('save-on');
        // Edit every test chunk after the first pass then save through the
        // unchanged native barrier. Include real block entity inventory NBT.
        await batch(set(finalBlocks[n]));
        await batch(['setblock 0 65 0 chest','item replace block 0 65 0 container.0 with emerald '+(n+5)]);
        assert.ok((await batch('save-all flush')).includes('Saved the game'));
        const after=await status(active,false);
        await batch('forceload remove -64 -64 63 63');
        return {restart:!!n,paused:!!n,verified:sites.length,frame,after};
    });
    const {read}=openTestSave(root,results.world);
    for(const [x,z] of sites){
        const chunk=read('','region',x>>4,z>>4);
        const {palette,data}=chunk.sections.find(s=>s.Y===4).block_states;
        assert.ok(palette.length>1&&palette.length<=16);
        assert.equal(data[0].length,2);
        assert.equal(palette[data[0][1]&15].Name,'minecraft:'+finalBlocks[pass]);
        if(!x&&!z){
            const slot=chunk.block_entities.find(v=>v.x===0&&v.y===65&&v.z===0).Items.find(i=>i.Slot===0);
            assert.equal(slot.id,'minecraft:emerald');
            assert.equal(slot.Count,pass+5);
        }
    }
    const row=results.runs.at(-1);
    row.disk={blocks:sites.length,emeralds:pass+5};
    console.log('autosave',mode,pass,JSON.stringify(row));
}
save();

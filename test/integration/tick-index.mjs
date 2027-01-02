// Repeatedly replace active blocks at both ends of a section after sampling
// has begun. The observer reads the real world again after a cold restart.
import assert from 'node:assert/strict';
import fs from 'node:fs';
import {lab,nums} from './lab.mjs';
import {createRequire} from 'node:module';
import {followTeleports} from './teleport.mjs';
const mc=createRequire(import.meta.url)('minecraft-protocol');

const [dir,id,mode='auto']=process.argv.slice(2);
assert.ok(['auto','disabled','guard'].includes(mode));
const {session,save,results}=lab(fs.realpathSync(dir),id,mode,'tickindex',{clients:true});
assert.ok(results.mods.includes('regionforge-1.20.1-0.5.9.jar'));
assert.equal(results.mods.length>1,mode==='guard');
if(mode==='disabled')assert.ok(results.policy.includes('random-tick-index=false'));
const sites=[[-384,-384],[384,-384],[-384,384],[384,384]];
const each=fn=>sites.flatMap(([x,z],i)=>fn(x,z,i));
const loaded=each((x,z,i)=>'execute if loaded '+x+' 64 '+z+' run say INDEX_LOAD_'+i+'_OK');
const verify=each((x,z,i)=>'execute if block '+x+' 64 '+z+' redstone_ore[lit=false] if block '+
    (x+15)+' 79 '+(z+15)+' redstone_ore[lit=false] if block '+(x+7)+' 67 '+(z+7)+' lava[level=0] run say INDEX_PROOF_'+i+'_OK');
const ok=out=>sites.every((_,i)=>out.includes('[Server] INDEX_PROOF_'+i+'_OK'));
for(let pass=0;pass<2;pass++){
    await session(async({batch,until,n,port})=>{
        const users=[],errors=[];
        let closing=false;
        try {
            for(let i=0;i<sites.length;i++){
                const name='TickSample'+i;
                const client=mc.createClient({host:'127.0.0.1',port,username:name,version:'1.20.1',
                    auth:'offline',hideErrors:true,checkTimeoutInterval:60000});
                const user={name,client,ready:false};
                users.push(user);
                followTeleports(client,pos=>{user.ready=true;user.x=pos.x;user.z=pos.z},{echo:false});
                client.on('error',err=>{if(!closing)errors.push(err.message)});
                client.on('end',()=>{if(!closing)errors.push('unexpected disconnect')});
            }
            await until('list',s=>users.every(u=>u.ready)&&s.includes('There are 4 of a max of 4'));
            await batch(each((x,z,i)=>'tp '+users[i].name+' '+(x+8.5)+' 85 '+(z+8.5)));
            await until('list',()=>users.every((u,i)=>u.x===sites[i][0]+8.5&&u.z===sites[i][1]+8.5));
            // A teleport confirmation alone leaves the server's chunk tracking
            // at the old position. Submit the normal client movement update.
            for (const u of users) u.client.write('position',{x:u.x,y:85,z:u.z,onGround:false});
            await batch('list');
            const status=async active=>{
                const line=(await batch('regionforge randomindex')).match(/randomIndex active=[^\r\n]+/)?.[0]||'';
                assert.ok(line.includes('active='+active+' '),line);
                const fields=nums(line);
                assert.equal(fields.mismatches,0);
                return fields;
            };
            const active=mode==='auto';
            if(active){
                for(const setting of ['safe','off','auto']){
                    await batch('regionforge '+setting);
                    await status(setting==='auto');
                }
            }
            await batch(each((x,z)=>'forceload add '+x+' '+z));
            await until(loaded,out=>sites.every((_,i)=>out.includes('[Server] INDEX_LOAD_'+i+'_OK')));
            if(n)assert.ok(ok(await batch(verify)),'cold restart lost block or lava');
            else await batch(each((x,z)=>[
                'fill '+[x+6,66,z+6,x+8,68,z+8,'stone'].join(' '),
                'setblock '+[x+7,67,z+7,'lava'].join(' ')
            ]));
            let previous=await status(active);
            if(active) {
                await batch('gamerule randomTickSpeed 3');
                await until('regionforge randomindex',s=>nums(s).indexHits>=5000);
                await batch('gamerule randomTickSpeed 0');
                previous=await status(true);
                assert.ok(previous.indexProbes>=256);
            }
            for(let i=0;i<3;i++){
                await batch('gamerule randomTickSpeed 0');
                const set=each((x,z)=>['setblock '+[x,64,z,'redstone_ore[lit=true]'].join(' '),
                    'setblock '+[x+15,79,z+15,'redstone_ore[lit=true]'].join(' ')]);
                await batch(set);
                assert.ok(ok(await batch(verify.map(s=>s.replaceAll('lit=false','lit=true')))));
                await batch('gamerule randomTickSpeed 512');
                await until([...verify,'regionforge randomindex'],
                    s=>ok(s)&&(!active||nums(s).indexFluids>previous.indexFluids),15000);
                const now=await status(active);
                if(active) {
                    assert.ok(now.indexHits>previous.indexHits && now.indexPages>=previous.indexPages);
                    assert.ok(now.indexEdits>previous.indexEdits && now.indexMarks<=now.indexEdits);
                    if(!i)assert.ok(now.indexMarks>0);
                    assert.ok(now.indexProbes>0 && now.indexMisses>previous.indexMisses);
                    assert.ok(now.indexFluids>previous.indexFluids && now.indexBlocks>=previous.indexBlocks+8);
                    assert.equal(now.indexProbes,Math.min(now.indexHits,256)+Math.floor(now.indexHits/1024));
                } else assert.equal(now.indexHits+now.indexProbes+now.indexMisses+now.indexPages+now.indexBlocks+now.indexFluids+now.indexEdits+now.indexMarks,0);
                previous=now;
            }
            await batch('gamerule randomTickSpeed 0');
            await batch(each((x,z)=>'forceload remove '+x+' '+z));
            console.log(mode,n,'24 updates',JSON.stringify(previous));
            assert.deepEqual(errors,[]);
            return {restart:!!n,updates:24,...previous};
        } finally {
            closing=true;
            for (const u of users)u.client.end('complete');
            await until('list',s=>s.includes('There are 0 of a max of 4'));
        }
    });
}
save();

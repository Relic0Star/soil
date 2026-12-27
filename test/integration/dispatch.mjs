// Age is a live counter on each individual animal. Use dummy objectives
// to compare the same entity's value across both sides of a policy change.
import assert from 'node:assert/strict';
import {nums} from './lab.mjs';
export async function dispatchTrial({batch,delay,mode,workers,total,count,census,game}) {
    await batch(['scoreboard objectives add age_init dummy','scoreboard objectives add age_end dummy']);
    const phases=[];
    for(const policy of (mode==='auto'?['auto','safe','off','auto']:['auto'])){
        const target=policy==='auto'?84:21;
        const on=mode==='auto'&&policy==='auto';
        const first=await batch(['regionforge '+policy,'time query gametime','regionforge status',
            'execute store result score begin count run time query gametime',
            'execute as @e[tag=rf_live] store result score @s age_init run data get entity @s Age']);
        const a=nums(first),start=game(first);
        assert.ok(first.includes('adaptiveDispatch='+on+' '));
        assert.equal(a.workers,workers);
        assert.ok(Number.isFinite(start));
        let now=start;
        for(let k=0;k<30&&now-start<target;k++){
            await delay(Math.max(75,(target-(now-start))*50));
            now=game(await batch('time query gametime'));
        }
        const end=await batch(['time query gametime','regionforge status',...count,
            'execute store result score elapsed count run time query gametime',
            'scoreboard players operation elapsed count -= begin count',
            'execute as @e[tag=rf_live] store result score @s age_end run data get entity @s Age',
            'execute as @e[tag=rf_live] run scoreboard players operation @s age_init -= @s age_end',
            'scoreboard players set matched count 0',
            'execute as @e[tag=rf_live] if score @s age_init = elapsed count run scoreboard players add matched count 1',
            'scoreboard players get matched count']);
        const b=nums(end);
        const row={policy,elapsed:game(end)-start,matched:Number(end.match(/matched has (\d+) \[count\]/)?.[1])};
        assert.ok(row.elapsed>=target && row.elapsed<300 && census(end));
        assert.equal(row.matched,total,'an animal missed a tick or was visited twice');
        for(const name of ['serialSamples','parallelSamples','serialChoices','parallelChoices','serialRuns','parallelRuns',
                'animalTicks','entityBatches','entityGroups']){
            row[name]=b[name]-a[name];
            assert.ok(Number.isSafeInteger(row[name])&&row[name]>=0,name);
        }
        if(on){
            assert.equal(row.serialSamples,16);
            assert.equal(row.parallelSamples,16);
            assert.equal(row.serialChoices+row.parallelChoices,1);
            assert.equal(row.serialRuns,row.serialChoices*(row.elapsed-32));
            assert.equal(row.parallelRuns,row.parallelChoices*(row.elapsed-32));
            assert.equal(row.entityBatches,row.parallelSamples+row.parallelRuns);
        }else{
            assert.equal(row.serialSamples+row.parallelSamples+row.serialChoices+row.parallelChoices+row.serialRuns+row.parallelRuns,0);
            assert.equal(row.entityBatches,mode==='disabled'?row.elapsed:0);
        }
        assert.equal(row.animalTicks,row.entityBatches*total);
        assert.equal(row.entityGroups,row.entityBatches*4);
        assert.equal(b.errors+b.clockErrors+b.decodeErrors,0);
        console.log('dispatch',JSON.stringify(row));
        phases.push(row);
    }
    return {workers,animals:total,phases};
}

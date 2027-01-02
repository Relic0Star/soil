// Offline marker gaps only. The transcript does not establish process exit or I/O time.
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import {fileURLToPath} from 'node:url';

export function shutdownPhases(text){
    assert.ok(text.endsWith('\n'),'Truncated transcript');
    const lines=text.split(/\r?\n/);
    const stop=lines.indexOf('>>> stop');
    assert.ok(stop>=0&&stop===lines.lastIndexOf('>>> stop'),'Expected one stop command');
    const flush=lines.lastIndexOf('>>> save-all flush',stop);
    assert.ok(flush>=0&&lines[flush-1]!==lines[flush],'Missing or repeated final flush');
    const batch=/^>>> say (RF_END_[1-9]\d*_DONE)$/.exec(lines[flush+1]);
    assert.ok(batch,'Missing final batch marker');
    let flushed=false,acknowledged=false,start,saved,world,previous=-1;
    const markers=new Map();
    for(let i=flush+2;i<lines.length;i++){
        const line=lines[i];
        if(i===stop){
            assert.ok(acknowledged,'Final flush not acknowledged before stop');
            continue;
        }
        assert.ok(!line.startsWith('>>> '),'Unexpected command after final flush');
        const entry=/^\[([^\]]*)\] \[Server thread\/INFO\] \[minecraft\/MinecraftServer\]: (.*)$/.exec(line);
        if(!entry)continue;
        const [,clock,message]=entry;
        const stamp=/^([01]\d|2[0-3]):([0-5]\d):([0-5]\d)$/.exec(clock);
        assert.ok(stamp,'Invalid server timestamp');
        const [,hour,minute,second]=stamp;
        const time=hour*3600+minute*60+Number(second);
        assert.ok(time>=previous,'Server clock moved backwards');
        previous=time;
        if(message==='Saved the game'){
            assert.ok(i<stop&&!flushed,'Unexpected final save');
            flushed=true;
        }else if(/^(?:\[Not Secure\] )?\[Server\] RF_END_/.test(message)){
            const reply=message.replace(/^\[Not Secure\] /,'');
            assert.ok(i<stop&&flushed&&!acknowledged&&reply==='[Server] '+batch[1],'Unexpected final batch reply');
            acknowledged=true;
        }
        if(i<stop){
            assert.notEqual(message,'Stopping server','Shutdown before stop command');
            continue;
        }
        if(message==='Stopping server'){
            assert.equal(start,undefined,'Repeated shutdown');
            start=time;
        }else if(message==='ThreadedAnvilChunkStorage: All dimensions are saved'){
            assert.ok(start!==undefined&&saved===undefined,'Unexpected save completion');
            saved=time;
        }else if(message.startsWith('Saving chunks for level ')){
            const chunk=/^Saving chunks for level 'ServerLevel\[(rf-[a-z0-9-]+)\]'\/([a-z0-9_.-]+:[a-z0-9_./-]+)$/.exec(message);
            assert.ok(chunk&&start!==undefined&&saved===undefined,'Unexpected chunk save');
            const [,name,dimension]=chunk;
            world??=name;
            assert.equal(name,world,'Mixed worlds');
            assert.ok(!markers.has(dimension),'Repeated dimension '+dimension);
            markers.set(dimension,time);
        }
    }
    assert.ok(saved!==undefined,'Incomplete shutdown');
    for(const id of ['minecraft:overworld','minecraft:the_nether','minecraft:the_end'])
        assert.ok(markers.has(id),'Missing dimension '+id);
    const phases=Array.from(markers).map(([dimension,time],i,all)=>({
        dimension,secondsToNextMarker:(all[i+1]?.[1]??saved)-time
    }));
    return {stopToSavedSeconds:saved-start,phases};
}

if(process.argv[1]&&path.resolve(process.argv[1])===fileURLToPath(import.meta.url)){
    const [file,...extra]=process.argv.slice(2);
    assert.ok(file&&!extra.length&&path.basename(path.dirname(file))==='test-results'&&/^rf-[a-z0-9-]+\.log$/.test(path.basename(file)),
        'shutdown-phases.mjs <test-results/rf-*.log>');
    assert.ok(fs.lstatSync(path.dirname(file)).isDirectory()&&fs.lstatSync(file).isFile(),'Expected a regular lab transcript');
    console.log(JSON.stringify(shutdownPhases(fs.readFileSync(file,'utf8')),null,2));
}

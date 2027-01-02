// Loopback-only integration harness. Keeps the full transcript and JAR hashes.
import fs from 'node:fs';
import path from 'node:path';
import net from 'node:net';
import crypto from 'node:crypto';
import {spawn} from 'node:child_process';
import {finished} from 'node:stream/promises';
import {fileURLToPath} from 'node:url';
import {setTimeout as delay} from 'node:timers/promises';
import assert from 'node:assert/strict';

const dir = path.dirname(fileURLToPath(import.meta.url));
const stopLimit=85000;
const flushed=/^(?:\[\d\d:\d\d:\d\d\] \[Server thread\/INFO\] \[minecraft\/MinecraftServer\]: )?Saved the game\r?$/m;
export function checkShutdown(output,from,mode,elapsed,timedOut){
    assert.ok(!timedOut&&elapsed>=0&&elapsed<stopLimit,'Server shutdown timeout or premature exit');
    const tail=output.slice(from);
    const stop=tail.search(/^(?:\[\d\d:\d\d:\d\d\] \[Server thread\/INFO\] \[minecraft\/MinecraftServer\]: )?Stopping server\r?$/m);
    assert.ok(stop>=0,'Missing server stop marker');
    assert.match(tail.slice(stop),/^(?:\[\d\d:\d\d:\d\d\] \[Server thread\/INFO\] \[minecraft\/MinecraftServer\]: )?ThreadedAnvilChunkStorage: All dimensions are saved\r?$/m);
    if(mode!=='baseline'){
        assert.match(tail,/^(?:\[\d\d:\d\d:\d\d\] \[Server thread\/INFO\] \[de\.re\.RegionForge\/\]: )?\[RegionForge\] All worker threads stopped\r?$/m);
        assert.doesNotMatch(output,/A detached mod task ignored shutdown|Detached clock worker still running/);
    }
    const handoff=[...tail.matchAll(/^\[\d\d:\d\d:\d\d\] \[Server thread\/INFO\] \[de\.re\.RegionForge\/\]: \[RegionForge\] Final save (begin|end) (.*)$/gm)];
    if(handoff.length){
        assert.notEqual(mode,'baseline','Unexpected Soil write pool on pure Forge');
        assert.deepEqual(handoff.map(m=>m[1]),['begin','end']);
        const [first,last]=handoff;
        assert.ok(first.index<stop && last.index>tail.indexOf('All dimensions are saved',stop)
            && tail.indexOf('[RegionForge] All worker threads stopped')>last.index,'Final write pool shutdown order');
        const before=nums(first[2]),after=nums(last[2]);
        assert.equal(before.writeErrors,0);
        assert.equal(after.writeErrors,0);
        for(const key of ['writeBatches','chunksWritten','writeInline','writePeak'])
            assert.ok(after[key]>=before[key],key+' decreased during final save');
    }
}
export const nums = s => Object.fromEntries(Array.from(s.matchAll(/\b(\w+)=(-?\d+(?:\.\d+)?)(?=\s|$|,)/g),m=>[m[1],Number(m[2])]));
export function lab(folder, profile, mode, prefix='live', {clients=false,monsters=false}={}) {
    const root=fs.realpathSync(folder), file=p=>path.join(root,p);
    if(!/^[a-z0-9-]+$/.test(profile)||!/^[-a-z0-9]+$/.test(prefix))throw Error('Unsafe world name');
    const world='rf-'+prefix+'-'+profile;
    const logfile=file('test-results/'+world);
    const existing=name=>fs.lstatSync(name,{throwIfNoEntry:false});
    const reports=existing(file('test-results'));
    assert.ok(!reports||reports.isDirectory(),'Expected a private test-results directory');
    assert.ok(fs.existsSync(file('.regionforge-test-only')) && !existing(file(world))
        && !existing(logfile+'.log') && !existing(logfile+'.log.exit.json') && !existing(logfile+'.json'),'Use a fresh test profile');
    assert.match(fs.readFileSync(file('eula.txt'),'utf8'),/^eula=true\s*$/mi);
    const mods=fs.readdirSync(file('mods')).filter(s=>s.endsWith('.jar')).sort();
    const sha256=Object.fromEntries(mods.map(m=>[m,crypto.createHash('sha256').update(fs.readFileSync(file('mods/'+m))).digest('hex')]));
    const results={mode,world,profile,mods,sha256,runs:[]};
    const config=file('config/regionforge.properties');
    if(fs.existsSync(config))results.policy=fs.readFileSync(config,'utf8').split(/\r?\n/).filter(l=>l.trim()&&!l.startsWith('#'));
    const props=fs.readFileSync(path.join(dir,'server.properties'),'utf8').replace('level-name=world','level-name='+world)
        .replace('spawn-npcs=false','spawn-npcs='+(prefix==='village'));
    assert.match(props,/^server-ip=127\.0\.0\.1$/m);
    fs.writeFileSync(file('server.properties'),props+'\nenable-command-block=false\n');
    fs.mkdirSync(file('test-results'),{recursive:true});
    const java=process.env.JAVA_HOME?path.join(process.env.JAVA_HOME,'bin',process.platform==='win32'?'java.exe':'java'):'java';
    const args='@libraries/net/minecraftforge/forge/1.20.1-47.4.32/'+(process.platform==='win32'?'win_args.txt':'unix_args.txt');
    async function session(fn) {
        const n=results.runs.length;
        const transcript=logfile+(n?'-'+n:'')+'.log';
        const receipt=transcript+'.exit.json';
        assert.ok(!existing(transcript)&&!existing(receipt),'Use a fresh test profile');
        let port,clientProps;
        if(clients) {
            assert.ok(['residents','player-reentry','goals','packets','viewers','spawning','walkers','watch','arrivals','tickindex'].includes(prefix));
            port=await new Promise((resolve,reject)=>{
                const socket=net.createServer();
                socket.once('error',reject);
                socket.listen(0,'127.0.0.1',()=>{const p=socket.address().port;socket.close(()=>resolve(p))});
            });
            const local=props.replace('server-port=0','server-port='+port)
                .replace('spawn-monsters=false','spawn-monsters='+(prefix==='goals'||monsters))
                .replace('online-mode=true','online-mode=false')
                .replace('enforce-secure-profile=true','enforce-secure-profile=false');
            assert.match(local,/^server-ip=127\.0\.0\.1$/m);
            clientProps=local+'\nenable-command-block=false\nallow-flight=true\ngamemode=creative\n';
        }
        const flight=process.argv.includes('--record-cpu')&&!n;
        if(flight){
            assert.ok(mode==='auto'&&mods.length===1&&prefix==='live','Use the isolated, uninstrumented mod set');
            assert.ok(!fs.existsSync(logfile+'.jfr'),'Use a fresh recording name');
        }
        const log=fs.createWriteStream(transcript,{fd:fs.openSync(transcript,'wx')});
        const written=finished(log).catch(error=>error);
        let record;
        try {
            if(clients)fs.writeFileSync(file('server.properties'),clientProps);
            record=await run(fn,n,port,flight,log,receipt);
        } finally {
            log.end();
            if(clients)fs.writeFileSync(file('server.properties'),props+'\nenable-command-block=false\n');
            const failure=await written;
            if(failure)throw failure;
        }
        results.runs.push(record);
    }
    async function run(fn,n,port,flight,log,receipt) {
        const child=spawn(java,[...(flight?['-XX:FlightRecorderOptions=stackdepth=144',
            '-XX:StartFlightRecording=filename=test-results/'+world+'.jfr,settings=profile,dumponexit=true,maxsize=96m,jdk.ExecutionSample#period=2ms,jdk.ThreadCPULoad#period=100ms']:[]),
            '-Dfile.encoding=UTF-8','-Dterminal.jline=false','-Dterminal.ansi=false',
            '-Dforge.disableUpdateChecker=true','-XX:ActiveProcessorCount=8','-Xms512M','-Xmx2304M',args,'nogui'],
            {cwd:root,windowsHide:true,stdio:'pipe'});
        let output='',ended=false,seq=0,exitedAt,inputError;
        child.stdin.on('error',error=>{inputError=error});
        const done=new Promise(resolve=>{
            let failure;
            child.on('error',error=>{failure=error;if(!child.pid)ended=true});
            // Exit fixes the deadline. Close also waits for the final stdout/stderr bytes.
            child.once('exit',()=>{ended=true;exitedAt=performance.now()});
            child.once('close',(code,signal)=>resolve(failure?.message??signal??code));
        });
        for(const stream of [child.stdout,child.stderr]){
            stream.setEncoding('utf8');
            stream.on('data',s=>{output+=s;log.write(s)});
        }
        const wait=async (match,from=0,ms=60000,lineEnd=false)=>{
            const end=Date.now()+ms;
            while(lineEnd ? !output.includes(match+'\n',from)&&!output.includes(match+'\r\n',from)
                : !output.includes(match,from)){
                if(inputError)throw inputError;
                if(ended||Date.now()>end)throw Error('Server did not report '+match+'\n'+output.slice(-1800));
                await delay(12);
            }
        };
        const send=lines=>{
            if(ended)throw Error('Unexpected exit\n'+output.slice(-1400));
            log.write(lines.map(line=>'>>> '+line+'\n').join(''));
            child.stdin.write(lines.join('\n')+'\n');
        };
        const batch=async lines=>{
            const from=output.length, marker='RF_END_'+(++seq)+'_DONE';
            send([...(typeof lines==='string'?[lines]:lines),'say '+marker]);
            // Do not interleave the next command with a split reply line.
            await wait(marker,from,60000,true);
            const out=output.slice(from);
            assert.doesNotMatch(out,/Unknown or incomplete command|Incorrect argument for command|unexpected error occurred|Exception executing command|Error executing command/i);
            return out;
        };
        const until=async (lines,condition,ms=45000)=>{
            const end=Date.now()+ms;
            for(;;){
                const out=await batch(lines);
                if(condition(out))return out;
                if(Date.now()>end)throw Error('Condition timeout\n'+out.slice(-1500));
                await delay(150);
            }
        };
        let record,stopFrom,stopAt,timedOut=false,finalFlushMs=null;
        try {
            await wait('Done (',0,100000);
            const list=await batch(['forge mods','gamerule doMobSpawning false','gamerule doWeatherCycle false',
                'gamerule randomTickSpeed 0','gamerule maxEntityCramming 0','gamerule doFireTick false','gamerule doDaylightCycle false']);
            assert.match(list,/forge \(47\.4\.32\)/);
            if(mode!=='baseline')assert.match(list,/regionforge \(0\.5\.9\)/);
            record=await fn({batch,until,wait,send,text:()=>output,delay,n,port});
            const flushAt=performance.now();
            assert.match(await batch('save-all flush'),flushed);
            finalFlushMs=performance.now()-flushAt;
        } finally {
            stopFrom=output.length;
            if(!ended){
                stopAt=performance.now();
                send(['stop']);
            }
            const timeout=setTimeout(()=>{if(!ended){timedOut=true;child.kill()}},stopLimit);
            const code=await done;
            clearTimeout(timeout);
            const stopMs=stopAt===undefined||exitedAt===undefined?null:exitedAt-stopAt;
            timedOut ||= stopMs!==null && stopMs>=stopLimit;
            fs.writeFileSync(receipt,JSON.stringify({finalFlushMs,stopMs,timedOut,
                exitCode:exitedAt===undefined?null:child.exitCode,signal:child.signalCode})+'\n',{flag:'wx'});
            assert.ok(!timedOut,'Server shutdown timeout');
            if(code!==0)throw Error('Server failed '+code+'\n'+output.slice(-1900));
            if(inputError)throw inputError;
        }
        if(clients)assert.equal((output.match(/moved too quickly|moved wrongly|was kicked for floating/g)||[]).length,0,'movement corrections');
        checkShutdown(output,stopFrom,mode,exitedAt-stopAt,timedOut);
        assert.doesNotMatch(output,/Encountered an unexpected exception|Exception ticking|Exception in server tick|Failed to handle packet|ConcurrentModificationException|deadlock detected|Task failed|RF_.+_FAILED|\[(?:[^\]]+)\/(?:ERROR|FATAL)\]/i);
        return record;
    }
    function save() {
        fs.writeFileSync(logfile+'.json',JSON.stringify(results,null,2)+'\n',{flag:'wx'});
        console.log('PASS',world,mode);
    }
    return {session,save,results};
}

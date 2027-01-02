import assert from 'node:assert/strict';
import childProcess from 'node:child_process';
import {EventEmitter} from 'node:events';
import fs from 'node:fs';
import {syncBuiltinESMExports} from 'node:module';
import os from 'node:os';
import path from 'node:path';
import {PassThrough,Writable} from 'node:stream';
import {test} from 'node:test';
import {checkShutdown,lab} from './lab.mjs';

test('shutdown requires a new, ordered save on the server thread',()=>{
    const prefix='[12:34:56] [Server thread/INFO] [minecraft/MinecraftServer]: ';
    const saved=prefix+'ThreadedAnvilChunkStorage: All dimensions are saved\r\n';
    const stop=prefix+'Stopping server\r\n';
    const workers='[12:34:56] [Server thread/INFO] [de.re.RegionForge/]: [RegionForge] All worker threads stopped\r\n';
    const prior=saved+workers;
    const check=(tail,mode='safe',ms=123,expired=false)=>checkShutdown(prior+tail,prior.length,mode,ms,expired);
    const ok=workers+stop+saved;
    check(ok);
    check(stop+saved,'baseline');
    for(const bad of [workers+stop,workers+saved,workers+saved+stop,stop+saved,
        ok.replace('Storage:','Storage: [Server]'),ok.replace('ThreadedAnvil','[Server] ThreadedAnvil'),
        ok.replace('Server thread/INFO] [minecraft/MinecraftServer]: Threaded','IO-Worker/INFO] [minecraft/MinecraftServer]: Threaded'),
        'A detached mod task ignored shutdown. All of its commits were cancelled.\n'+ok])
        assert.throws(()=>check(bad),assert.AssertionError);
    check(ok,'safe',84999);
    for(const ms of [-1,85000,85001])assert.throws(()=>check(ok,'safe',ms),/shutdown timeout/);
    assert.throws(()=>check(ok,'safe',1,true),/shutdown timeout/);
});

test('a final write pool must finish after the save and before worker shutdown',()=>{
    const prefix='[12:34:56] [Server thread/INFO] [de.re.RegionForge/]: [RegionForge] ';
    const begin=prefix+'Final save begin writeBatches=3 chunksWritten=64 writePeak=3 writeInline=0 writeErrors=0\n';
    const end=begin.replace('begin','end').replace('=3 chunksWritten=64','=4 chunksWritten=96');
    const save='Stopping server\nThreadedAnvilChunkStorage: All dimensions are saved\n';
    const workers=prefix+'All worker threads stopped\n';
    checkShutdown(begin+save+end+workers,0,'auto',100,false);
    for(const bad of [save+end+workers,begin+save+workers,begin+end+save+workers,
        begin+save+workers+end,begin+save+end.replace('writeErrors=0','writeErrors=1')+workers,
        begin+save+end.replace('chunksWritten=96','chunksWritten=1')+workers])
        assert.throws(()=>checkShutdown(bad,0,'auto',100,false),assert.AssertionError);
});

// An aborted start can leave a transcript without ever creating a world.
// The next attempt must fail synchronously before touching the properties.
for(const suffix of ['.log','.log.exit.json','.json'])test('lab rejects a leftover '+suffix+' before setup',t=>{
    const root=fs.mkdtempSync(path.join(os.tmpdir(),'soil-lab-'));
    t.after(()=>fs.rmSync(root,{recursive:true,force:true}));
    const file=name=>path.join(root,name);
    fs.mkdirSync(file('mods'));
    fs.mkdirSync(file('test-results'));
    fs.writeFileSync(file('.regionforge-test-only'),'Disposable test server.\n');
    fs.writeFileSync(file('eula.txt'),'eula=false\n');
    fs.writeFileSync(file('server.properties'),'online-mode=true\n');
    const previous=file('test-results/rf-player-reentry-retry'+suffix);
    fs.writeFileSync(previous,'prior evidence');
    assert.throws(()=>lab(root,'retry','probe','player-reentry',{clients:true}),/fresh test profile/i);
    assert.equal(fs.readFileSync(file('server.properties'),'utf8'),'online-mode=true\n');
    assert.equal(fs.readFileSync(previous,'utf8'),'prior evidence');
});

test('failed client startup restores online mode and records no invented stop time',async t=>{
    const root=fs.mkdtempSync(path.join(os.tmpdir(),'soil-lab-'));
    const javaHome=process.env.JAVA_HOME;
    t.after(()=>{
        if(javaHome===undefined)delete process.env.JAVA_HOME;
        else process.env.JAVA_HOME=javaHome;
        fs.rmSync(root,{recursive:true,force:true});
    });
    const file=name=>path.join(root,name);
    fs.mkdirSync(file('mods'));
    fs.writeFileSync(file('.regionforge-test-only'),'Disposable test server.\n');
    fs.writeFileSync(file('eula.txt'),'eula=true\n');
    process.env.JAVA_HOME=file('missing-jdk');
    const {session,results}=lab(root,'spawn','probe','player-reentry',{clients:true});
    const before=fs.readFileSync(file('server.properties'),'utf8');
    assert.match(before,/^online-mode=true$/m);
    await assert.rejects(session(()=>assert.fail('unexpected launch')),/ENOENT/);
    assert.equal(fs.readFileSync(file('server.properties'),'utf8'),before);
    assert.equal(results.runs.length,0);
    const name=file('test-results/'+results.world+'.log');
    assert.deepEqual(JSON.parse(fs.readFileSync(name+'.exit.json','utf8')),
        {finalFlushMs:null,stopMs:null,timedOut:false,exitCode:null,signal:null});
});

test('a clean server exit is recorded but a failed transcript cannot commit the run',async t=>{
    const root=fs.mkdtempSync(path.join(os.tmpdir(),'soil-lab-'));
    t.after(()=>fs.rmSync(root,{recursive:true,force:true}));
    const file=name=>path.join(root,name);
    fs.mkdirSync(file('mods'));
    fs.writeFileSync(file('.regionforge-test-only'),'Disposable test server.\n');
    fs.writeFileSync(file('eula.txt'),'eula=true\n');
    const {session,results}=lab(root,'close','baseline');
    t.mock.method(childProcess,'spawn',()=>{
        const child=Object.assign(new EventEmitter(),{
            stdin:new PassThrough(),stdout:new PassThrough(),stderr:new PassThrough(),exitCode:0,signalCode:null
        });
        child.stdout.write('Done (0.1s)\n');
        child.stdin.setEncoding('utf8').on('data',commands=>{
            if(commands==='stop\n'){
                child.stdout.end('Stopping server\nThreadedAnvilChunkStorage: All dimensions are saved\n');
                child.emit('exit',0,null);
                child.emit('close',0,null);
                return;
            }
            const reply=commands.startsWith('forge mods')?'forge (47.4.32)':'Saved the game';
            child.stdout.write(reply+'\n[Server] '+commands.match(/say (RF_END_\d+_DONE)/)[1]+'\n');
        });
        return child;
    });
    try {
        syncBuiltinESMExports();
        await session(()=>'first');
        t.mock.method(fs,'createWriteStream',(_name,{fd})=>new Writable({
            write(chunk,encoding,done){fs.writeSync(fd,chunk);done()},
            final(done){fs.close(fd,error=>done(error??new Error('transcript close failed')))}
        }));
        await assert.rejects(session(()=>'second'),/transcript close failed/);
        assert.deepEqual(results.runs,['first']);
        const receipt=JSON.parse(fs.readFileSync(file('test-results/'+results.world+'-1.log.exit.json'),'utf8'));
        const {finalFlushMs,stopMs,...exit}=receipt;
        assert.ok(Number.isFinite(finalFlushMs)&&finalFlushMs>=0);
        assert.ok(Number.isFinite(stopMs)&&stopMs>=0&&stopMs<85000);
        assert.deepEqual(exit,{timedOut:false,exitCode:0,signal:null});
    } finally {
        t.mock.restoreAll();
        syncBuiltinESMExports();
    }
});

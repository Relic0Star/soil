import assert from 'node:assert/strict';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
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

// An aborted start can leave a transcript without ever creating a world.
// The next attempt must fail synchronously before touching the properties.
for(const suffix of ['.log','.json'])test('lab rejects a leftover '+suffix+' before setup',t=>{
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

// Test the actual distribution launcher on a disposable, local-only server.
// The operator must create the marker and accept the EULA in that test copy.
import fs from 'node:fs';
import path from 'node:path';
import crypto from 'node:crypto';
import assert from 'node:assert/strict';
import {spawn} from 'node:child_process';
import {setTimeout as delay} from 'node:timers/promises';

const [dir,profile='first']=process.argv.slice(2);
const bypass=process.argv.includes('--forge-only');
assert.ok(dir && /^[a-z0-9-]+$/.test(profile));
const root=fs.realpathSync(dir), file=p=>path.join(root,p);
assert.ok(fs.existsSync(file('.regionforge-test-only')));
assert.match(fs.readFileSync(file('eula.txt'),'utf8'),/^eula=true\s*$/mi);
// A previous bypass-only world failed in the Forge surface generator.
// Use the same terrain for both launch paths. Keep this 64-bit seed as text.
const testSeed='1406192349619299901';
const before=fs.readFileSync(file('server.properties'),'utf8');
assert.match(before,/^server-ip=127\.0\.0\.1\s*$/m);
assert.match(before,/^online-mode=true\s*$/m);
assert.match(before,/^level-type=minecraft\\?:normal\s*$/m);
assert.match(before,/^gamemode=survival\s*$/m);
const world='rf-survival-'+profile;
assert.ok(!fs.existsSync(file(world)),'Use a fresh test world');
const mods=fs.readdirSync(file('mods')).filter(p=>p.endsWith('.jar'));
assert.ok(mods.length===1&&mods[0].startsWith('regionforge-'));
const digest=p=>crypto.createHash('sha256').update(fs.readFileSync(file(p))).digest('hex');
const dos=process.platform==='win32';
const report={profile,bypass,launcher:dos?(bypass?'start-forge-only.bat':'start.bat'):'start.sh',onlineMode:true,host:'127.0.0.1',gameMode:'survival',
    normalTerrain:true,mods,sha256:digest('mods/'+mods[0]),setupSha256:digest('regionforge-setup.jar'),sessions:[]};
const output=file('test-results');
fs.mkdirSync(output,{recursive:true});
async function run(restart){
    const log=fs.createWriteStream(path.join(output,world+(restart?'-restart':'')+'.log'));
    const env={...process.env,REGIONFORGE_NOPAUSE:'1',JAVA_TOOL_OPTIONS:'-Dterminal.jline=false -Dterminal.ansi=false -Dforge.disableUpdateChecker=true'};
    if(dos){delete env.JAVA_HOME;delete env.JAVA17_HOME;}
    const start=Date.now(),child=spawn(dos?'cmd.exe':'sh',dos?['/d','/c',report.launcher]:['start.sh',...(bypass?['--forge-only']:[])],{cwd:root,windowsHide:true,stdio:'pipe',env});
    let text='',ended=false,seq=0;
    const done=new Promise(resolve=>{
        child.once('exit',code=>{ended=true;resolve(code)});
        child.once('error',e=>{ended=true;text+=e.message;resolve(-1)});
    });
    for(const stream of [child.stdout,child.stderr]){
        stream.setEncoding('utf8');
        stream.on('data',data=>{text+=data;log.write(data)});
    }
    async function wait(token,from=0,ms=90000){
        const until=Date.now()+ms;
        while(!text.includes(token,from)){
            if(ended||Date.now()>until)throw Error('Expected '+token+'\n'+text.slice(-2200));
            await delay(65);
        }
    }
    function send(line){log.write('>>> '+line+'\n');child.stdin.write(line+'\n')}
    async function batch(lines){
        const n=text.length, token='RF_START_'+(++seq)+'_OK';
        send([...lines,'say '+token].join('\n'));
        await wait('[Server] '+token,n);
        return text.slice(n);
    }
    async function poll(checks,labels,tries=100){
        for(let i=0;i<tries;i++){
            const data=await batch(checks);
            if(labels.every(label=>data.includes('[Server] '+label)))return;
            await delay(250);
        }
        throw Error('Expected '+labels.join(' '));
    }
    try {
        await wait('Done (',0,240000);
        assert.match(text,/Verified 96 Forge installation JARs/);
        assert.match(text,/Starting Minecraft server on 127\.0\.0\.1:0/);
        const current={restart,startMs:Date.now()-start};
        const info=await batch(['forge mods',...(bypass?[]:['regionforge status']),'seed','gamerule doMobSpawning false',
            'forceload add 0 0','execute in minecraft:the_nether run forceload add 0 0']);
        assert.match(info,/regionforge \(0\.5\.0\)/);
        assert.ok(info.includes('Seed: ['+testSeed+']'),'launcher lost the requested seed');
        current.observedSeed=testSeed;
        if(bypass)assert.match(text,/Forge-only boot: RegionForge mixins and worker pools disabled/);
        else assert.match(info,/dimensions=parallel/);
        await poll(['execute if loaded 8 112 8 run say RF_OWL','execute in minecraft:the_nether if loaded 1 112 1 run say RF_NEL'],['RF_OWL','RF_NEL']);
        if(!restart){
            await batch([
                'fill 5 108 5 11 116 11 air','fill 6 110 8 9 114 8 obsidian','fill 7 111 8 8 113 8 nether_portal[axis=x]',
                'execute in minecraft:the_nether run fill 0 108 0 5 116 4 air',
                'execute in minecraft:the_nether run fill 0 110 1 3 114 1 obsidian',
                'execute in minecraft:the_nether run fill 1 111 1 2 113 1 nether_portal[axis=x]',
                'setblock 10 110 10 minecraft:barrel{Items:[{Slot:0b,id:"minecraft:emerald",Count:37b}]}',
                'summon minecraft:item 7.5 111.5 8.5 {PickupDelay:32767s,NoGravity:1b,Age:-32768s,Item:{id:"minecraft:diamond",Count:1b},Tags:["rf_launch_portal"]}'
            ]);
        }
        await poll(['execute in minecraft:the_nether positioned 1 112 1 if entity @e[type=minecraft:item,tag=rf_launch_portal,distance=..20] run say RF_NETHER_OK',
            'execute if block 10 110 10 minecraft:barrel{Items:[{Slot:0b,id:"minecraft:emerald",Count:37b}]} run say RF_BARREL_OK'],
            ['RF_NETHER_OK','RF_BARREL_OK'],50);
        current.netherPortal=true;current.barrel=true;
        await delay(900);
        const final=await batch(['save-all flush',...(bypass?[]:['regionforge status']),'forge tps']);
        const read=n=>Number(final.match(new RegExp('\\b'+n+'=(\\d+)'))?.[1]??0);
        current.portals=read('portals');current.worldPeak=read('worldPeak');current.worldBatches=read('worldBatches');
        if(bypass)assert.doesNotMatch(text,/worldBatches=|RegionForge-Region-|RegionForge-Dimension-/);
        else {
            assert.ok(current.worldPeak>=2 && current.worldBatches>1);
            if (!restart) assert.ok(current.portals>=1);
        }
        assert.equal(read('errors')+read('decodeErrors'),0);
        send('stop');
        assert.equal(await Promise.race([done,delay(90000,null,{ref:false})]),0);
        if(!bypass)assert.match(text,/All worker threads stopped/);
        assert.match(text,/All dimensions are saved/);
        assert.doesNotMatch(text,/Exception generating new chunk|ArrayIndexOutOfBoundsException|ConcurrentModificationException|Encountered an unexpected exception|Exception ticking world|Failed to start the minecraft server|Watchdog detected|Mixin apply failed|RegionForge: synchronous cross-dimension/);
        current.stopped=true;
        report.sessions.push(current);
        console.log('PASS launcher',current);
    }finally{
        if(!ended){
            send('stop');
            await Promise.race([done,delay(90000,null,{ref:false})]);
            if(!ended)throw Error('Server is unresponsive, inspect the test process');
        }
        log.end();
    }
}
try{
    const props=before.replace(/^level-seed=.*(?:\r?\n|$)/gm,'')
        .replace(/^level-name=.+$/m,'level-name='+world).replace(/^server-port=\d+/m,'server-port=0');
    fs.writeFileSync(file('server.properties'),props+'\nlevel-seed='+testSeed+'\n');
    await run(false);
    await run(true);
    report.passed=true;
} finally {
    fs.writeFileSync(file('server.properties'),before);
    fs.writeFileSync(path.join(output,world+'.json'),JSON.stringify(report,null,2)+'\n');
}

// Two full JVM lifetimes, no simulated login. Used for Forge mods requiring modded clients.
import fs from 'node:fs';
import path from 'node:path';
import crypto from 'node:crypto';
import assert from 'node:assert/strict';
import {spawn} from 'node:child_process';
import {setTimeout as delay} from 'node:timers/promises';

const [dirArg,label]=process.argv.slice(2);
assert.match(label,/^[a-z0-9-]{1,32}$/);
const dir=fs.realpathSync(dirArg);
const file=p=>path.join(dir,p);
const read=name=>fs.readFileSync(file(name),'utf8');
assert.equal(read('.regionforge-test-only').trim(),'Disposable test server.');
assert.match(read('eula.txt'),/^eula=true\s*$/m);
const original=read('server.properties');
assert.match(original,/^server-ip=127\.0\.0\.1\r?$/m);
assert.match(original,/^online-mode=true\r?$/m);
const world='soil-mixed-'+label;
assert.ok(!fs.existsSync(file(world)),'use a fresh test world');
const resultDir=file('test-results');
fs.mkdirSync(resultDir,{recursive:true});
const props=fs.readFileSync(new URL('../../test/integration/server.properties',import.meta.url),'utf8')
    .replace('level-name=world','level-name='+world);
for(const line of ['level-name='+world,'server-ip=127.0.0.1','server-port=0','online-mode=true','enforce-secure-profile=true'])
    assert.ok(props.replaceAll('\r','').split('\n').includes(line));
const java=process.env.JAVA_HOME?path.join(process.env.JAVA_HOME,'bin',process.platform==='win32'?'java.exe':'java'):'java';
function hashes() {
    const result={};
    for (const dir of ['mods','plugins','plugins/PlaceholderAPI/expansions','soil-libs']) {
        if (!fs.existsSync(file(dir))) continue;
        for (const name of fs.readdirSync(file(dir)).filter(n=>n.endsWith('.jar')).sort()) {
            const key=dir+'/'+name;
            result[key]=crypto.createHash('sha256').update(fs.readFileSync(file(key))).digest('hex');
        }
    }
    return result;
}
const before=hashes(),results=[];
const base='test-results/mixed-'+label;
async function launch(restart) {
    const checks=[];
    const fd=fs.openSync(file(base+'-'+Number(restart)+'.log'),'wx');
    const args=['-Xms512m','-Xmx2800m','-XX:ActiveProcessorCount=5','-Duser.language=en','-Dfile.encoding=UTF-8',
        '-Dworldedit.bukkit.adapter=dev.soil.worldedit.SoilAdapter',
        '@libraries/net/minecraftforge/forge/1.20.1-47.4.32/'+(process.platform==='win32'?'win_args.txt':'unix_args.txt'),'nogui'];
    const server=spawn(java,args,{cwd:dir,windowsHide:true,stdio:['pipe','pipe','pipe']});
    let log='',closed=false,exit,spawnError;
    for(const output of [server.stdout,server.stderr]) {
        output.setEncoding('utf8');
        output.on('data',s=>{log+=s;fs.writeSync(fd,s)});
    }
    server.stdin.on('error',e=>spawnError=e);
    server.on('error',e=>spawnError=e);
    const done=new Promise(resolve=>server.on('close',code=>{closed=true;exit=code;resolve()}));
    async function see(token,timeout=15000) {
        const end=Date.now()+timeout;
        while (!log.includes(token)) {
            if (closed||spawnError||Date.now()>end) throw spawnError||Error('Missing '+token+'; see '+base);
            await delay(65);
        }
        checks.push(token);
    }
    function cmd(line) { assert.ok(!closed);server.stdin.write(line+'\n'); }
    try {
        await see('Done (',210000);
        await see('Starting Minecraft server on 127.0.0.1:0');
        await see('enabled=9 failed=0');
        await see('Using dev.soil.worldedit.SoilAdapter as the Bukkit adapter');
        await see('WITNESS mod-to-plugin plugin:ready primary=true');
        await see('WITNESS plugin-to-mod mod:ready');
        await see('WITNESS async-to-owner');
        cmd('soilplugins channels');
        cmd('forge mods');
        cmd('regionforge status');
        cmd('soilhello dedicated');
        cmd('vault-info');
        cmd('papi version');
        cmd('lp info');
        await see('plugin:soilinterop/reply');
        await see('mod:soilcheck/check');
        await see('Hello CONSOLE dedicated online=0');
        await see('[Vault] Permission: LuckPerms');
        await see('PlaceholderAPI (2.11.6)');
        await see('Running LuckPerms v5.5.103');
        await see('dimensions=unreviewed-mods');
        cmd('forceload add 0 0');
        await delay(900);
        if (!restart) {
            cmd('setblock 2 80 2 create:andesite_casing');
            cmd('setblock 3 80 2 farmersdelight:stove[facing=north]');
            cmd('setblock 4 80 2 minecraft:chest[facing=west]{Items:[{Slot:5b,id:"create:andesite_alloy",Count:11b}]}');
        }
        cmd('execute if block 2 80 2 create:andesite_casing if block 3 80 2 farmersdelight:stove[facing=north] if block 4 80 2 minecraft:chest[facing=west] if data block 4 80 2 Items[{Slot:5b,id:"create:andesite_alloy",Count:11b}] run say SOIL_MIXED_STATE_OK');
        await see('SOIL_MIXED_STATE_OK');
        cmd('save-all flush');
        await see('Saved the game',45000);
    } finally {
        if(!closed) cmd('stop');
        const timeout=setTimeout(()=>{spawnError=Error('shutdown timeout');server.kill()},90000);
        await done;
        clearTimeout(timeout);
        fs.closeSync(fd);
    }
    if (spawnError) throw spawnError;
    assert.equal(exit,0);
    for (const token of ['WITNESS disable','Soil plugin runtime closed','All dimensions are saved']) await see(token);
    const bad=log.split(/\r?\n/).filter(s=>/^SEVERE:|^Exception in thread|^Caused by:|\/ERROR\]|^java\..*(Error|Exception):/.test(s));
    assert.deepEqual(bad,[]);
    assert.deepEqual(hashes(),before);
    results.push({restart,checks,code:exit});
}
try {
    fs.writeFileSync(file('server.properties'),props);
    await launch(false);
    await launch(true);
    fs.writeFileSync(file(base+'.json'),JSON.stringify({results,sha256:before},null,2)+'\n',{flag:'wx'});
    console.log('PASS mixed startup, save and restart with '+results.reduce((n,x)=>n+x.checks.length,0)+' checks');
} finally { fs.writeFileSync(file('server.properties'),original); }

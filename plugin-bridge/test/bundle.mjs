// Acceptance test of the three optional examples together. No test plugin or test mod.
import assert from 'node:assert/strict';
import {spawn} from 'node:child_process';
import {createHash} from 'node:crypto';
import fs from 'node:fs';
import net from 'node:net';
import path from 'node:path';
import {createRequire} from 'node:module';
import {setTimeout as delay} from 'node:timers/promises';
import {followTeleports} from '../../test/integration/teleport.mjs';

const args=process.argv.slice(2);
const checking=args[0]==='--check';
const historical=checking && args[1]==='--historical';
const proof=checking ? JSON.parse(fs.readFileSync(new URL(historical?'../test-results.json':'../common-results.json',import.meta.url),'utf8')) : null;
const version=historical?'0.1.1':'0.1.5';
const core=historical?'0.5.7':'0.5.9';
const manifest=JSON.parse(fs.readFileSync(new URL('plugins.json',import.meta.url),'utf8'));
const libs=fs.readFileSync(new URL('../dependencies.lock',import.meta.url),'utf8')
    .split(/\r?\n/).filter(l=>l.startsWith('runtime ')).map(l=>l.split(/\s+/));
const modes=['forgeperms','luckperms'];
const hash=data=>createHash('sha256').update(data).digest('hex');
const handler=mode=>mode==='forgeperms'?'luckperms:permission_handler':'soilplugins:bridge';
const routes=['mod:soilwhere/v1/position','plugin:soilwhere/v1/current'];
function expected(mode) {
    assert.ok(modes.includes(mode));
    const files={};
    for (const entry of ['mods/regionforge-1.20.1-'+core+'.jar','mods/soil-plugins-1.20.1-'+version+'.jar',
        'soil-libs/soil-runtime-1.20.1-'+version+'.jar','mods/soilwhere-mod.jar','plugins/soilwhere-plugin.jar',
        'plugins/soilplaceholders-plugin.jar','plugins/soilquietstop-plugin.jar']) {
        const name=path.basename(entry),dir=name.startsWith('regionforge-')?'../../build/':'../build/';
        files[entry]=checking?proof.sha256[name]:hash(fs.readFileSync(new URL(dir+name,import.meta.url)));
    }
    for (const [,sha,name] of libs) files['soil-libs/'+name]=sha;
    for (const entry of manifest) {
        const {name,sha256}=entry;
        if (name.startsWith('PlaceholderAPI-') || name.startsWith(mode==='forgeperms'?'LuckPerms-Forge-':'LuckPerms-Bukkit-'))
            files[(entry.type==='forge'?'mods/':'plugins/')+name]=sha256;
    }
    assert.equal(Object.keys(files).length,25);
    for (const digest of Object.values(files)) assert.match(digest,/^[a-f0-9]{64}$/);
    return files;
}
function receipt(mode) {
    const files=expected(mode);
    return hash(Object.keys(files).sort().map(k=>files[k]+'  '+k+'\n').join(''));
}
function verify(d,mode) {
    const {elapsedMs}=d;
    assert.ok(Number.isSafeInteger(elapsedMs)&&elapsedMs>=3000&&elapsedMs<45000);
    assert.deepEqual(d,{mode,handler:handler(mode),inventorySha256:receipt(mode),
        checks:[['initial',true,'UNSET','ALLOW'],['denied',false,mode==='forgeperms'?'UNSET':'DENY','DENY'],
            ['removed',true,'UNSET','ALLOW']],playerStopRefused:true,
        drained:true,dispatches:1,elapsedMs,code:0});
}
if (checking) {
    assert.equal(args.length,historical?2:1);
    assert.equal(proof.exampleBundles.length,2);
    modes.forEach((m,i)=>verify(proof.exampleBundles[i],m));
    console.log('PASS both example bundles, permission revocation, PlaceholderAPI and quiet shutdown');
} else {
    assert.equal(args.length,2,'Expected fresh test server directory and permission mode');
    await run(...args);
}
async function run(folder,mode) {
    const jars=expected(mode);
    const mc=createRequire(new URL('../../test/integration/package.json',import.meta.url))('minecraft-protocol');
    const root=fs.realpathSync(folder),file=p=>path.join(root,p);
    function regular(name) {
        const p=file(name),info=fs.lstatSync(p);
        assert.ok(info.isFile()&&info.nlink===1&&fs.realpathSync(p)===p,name);
        return fs.readFileSync(p);
    }
    function inventory() {
        const actual={};
        for(const dir of ['mods','plugins','soil-libs']) {
            assert.ok(fs.lstatSync(file(dir)).isDirectory());
            for(const name of fs.readdirSync(file(dir)).filter(n=>/\.jar$/i.test(n))) {
                const k=dir+'/'+name;
                actual[k]=hash(regular(k));
            }
        }
        assert.deepEqual(actual,jars);
    }
    assert.equal(regular('.regionforge-test-only').toString().trim(),'Disposable test server.');
    assert.match(regular('eula.txt').toString(),/^eula=true\s*$/m);
    assert.ok(fs.lstatSync(file('config')).isDirectory());
    const original=regular('server.properties');
    for(const key of ['server-ip=127.0.0.1','online-mode=true','level-name=world'])
        assert.ok(original.toString().split(/\r?\n/).includes(key));
    const aliases='config/soil-permissions.properties';
    for(const name of [aliases,'world','ops.json','usercache.json','test-results','plugins/PlaceholderAPI',
        'plugins/LuckPerms','config/luckperms']) assert.ok(!fs.lstatSync(file(name),{throwIfNoEntry:false}),'Fresh fixture required: '+name);
    inventory();
    const port=await new Promise((ok,fail)=>{
        const listener=net.createServer();
        listener.once('error',fail);
        listener.listen(0,'127.0.0.1',()=>{const p=listener.address().port;listener.close(()=>ok(p))});
    });
    const props=fs.readFileSync(new URL('../../test/integration/server.properties',import.meta.url),'utf8')
        .replace('server-port=0','server-port='+port).replace('online-mode=true','online-mode=false')
        .replace('enforce-secure-profile=true','enforce-secure-profile=false');
    for(const key of ['level-name=world','server-ip=127.0.0.1','server-port='+port,'online-mode=false',
        'enable-rcon=false','enable-query=false']) assert.ok(props.split(/\r?\n/).includes(key));
    fs.mkdirSync(file('test-results'));
    const fd=fs.openSync(file('test-results/examples.log'),'wx');
    let child,exit,bot,leaving=false,done=false,closed=false,stopSent=false,code=-1,output='',elapsedMs;
    const errors=[],messages=[],checks=[];
    const say=line=>{assert.ok(!closed);child.stdin.write(line+'\n')};
    async function wait(fn,label,ms=25000) {
        const end=Date.now()+ms;
        while(!fn()) {
            if(closed||errors.length||Date.now()>end) throw Error('Failed '+label+' '+errors.join(', '));
            await delay(30);
        }
    }
    async function consoleReply(command,expected) {
        const start=output.length;
        say(command);
        await wait(()=>output.includes(expected,start),expected);
    }
    function plain(value) {
        if(typeof value==='string') return value;
        if(Array.isArray(value)) return value.map(plain).join('');
        return value?(value.text||value.translate||'')+plain(value.with)+plain(value.extra):'';
    }
    async function playerReply(command,pattern) {
        const start=messages.length;
        bot.chat('/'+command);
        await wait(()=>messages.slice(start).some(s=>pattern.test(s)),command);
        await delay(200);
    }
    const player='SoilBundle';
    async function check(stage,allowed) {
        const label='Bundle-'+stage+'=';
        await consoleReply('papi parse '+player+' '+label+'%soil_native%|%soil_alias%|%soil_missing%|%soil_unknown%',
            label+[allowed,allowed,false,'%soil_unknown%'].join('|'));
        // Forge LuckPerms resolves inside the native handler. Bukkit exposes
        // the refusal as an explicit decision before consulting Forge.
        const explicit=!allowed&&mode==='luckperms'?'DENY':'UNSET',native=allowed?'ALLOW':'DENY';
        for (const node of ['soilwhere.position','soilbundle.where']) {
            await consoleReply('soilplugins permission '+player+' '+node,
                'Soil permission '+player+' '+node+' effective='+allowed+' explicit='+explicit+' forge='+native);
        }
        await playerReply('soilwhere',allowed?/^SoilWhere minecraft:overworld -?\d+ -?\d+ -?\d+$/:/^SoilWhere denied$/);
        checks.push([stage,allowed,explicit,native]);
    }
    fs.mkdirSync(file('world/serverconfig'),{recursive:true});
    fs.writeFileSync(file('world/serverconfig/forge-server.toml'),'[server]\npermissionHandler = "'+handler(mode)+'"\n',{flag:'wx'});
    fs.writeFileSync(file(aliases),'soilbundle.where=soilwhere.position\nsoilbundle.missing=soilwhere.missing\n',{flag:'wx'});
    try {
        fs.writeFileSync(file('server.properties'),props);
        const win=process.platform==='win32';
        const java=process.env.JAVA_HOME?path.join(process.env.JAVA_HOME,'bin',win?'java.exe':'java'):'java';
        child=spawn(java,['-Xms512m','-Xmx2600m','-XX:ActiveProcessorCount=5','-Duser.language=en',
            '-Dfile.encoding=UTF-8','-Dforge.disableUpdateChecker=true','-Dluckperms.auto-install-translations=false',
            '@libraries/net/minecraftforge/forge/1.20.1-47.4.32/'+(win?'win':'unix')+'_args.txt','nogui'],
            {cwd:root,windowsHide:true,stdio:['pipe','pipe','pipe']});
        exit=new Promise(resolve=>child.once('close',n=>{closed=true;code=n;resolve()}));
        child.once('error',e=>errors.push(e.message));
        child.stdin.on('error',e=>errors.push(e.message));
        for(const stream of [child.stdout,child.stderr]) {
            stream.setEncoding('utf8');
            stream.on('data',text=>{fs.writeSync(fd,text);output+=text});
        }
        await wait(()=>output.includes('Done (')&&output.includes('Active Forge permission handler '+handler(mode))&&
            output.includes('Soil placeholders active, aliases=3')&&
            output.includes('Soil plugins '+version+' | enabled='+(mode==='forgeperms'?4:5)+' failed=0'),'three examples ready',150000);
        await consoleReply('soilplugins channels',routes[1]);
        for(const name of routes)assert.ok(output.includes(name));
        bot=mc.createClient({host:'127.0.0.1',port,version:'1.20.1',username:player,auth:'offline',hideErrors:true});
        bot.on('error',e=>{if(!leaving)errors.push(e.message)});
        bot.on('end',()=>{done=true;if(!leaving)errors.push('disconnected')});
        bot.on('system_chat',packet=>{
            try{messages.push(plain(JSON.parse(packet.content)))}catch{messages.push(String(packet.content))}
        });
        let arrived=false;
        followTeleports(bot,()=>{arrived=true});
        await wait(()=>arrived,'login');
        await playerReply('soilquietstop start',/^SoilQuietStop requires the server console\.$/);
        await check('initial',true);
        await consoleReply('lp user '+player+' permission set soilwhere.position false','Set soilwhere.position to false');
        await check('denied',false);
        await consoleReply('lp user '+player+' permission unset soilwhere.position','Unset soilwhere.position');
        await check('removed',true);
        const positions=messages.filter(s=>s.startsWith('SoilWhere '));
        assert.equal(positions.length,3);
        assert.equal(positions[1],'SoilWhere denied');
        leaving=true;
        bot.end('complete');
        await wait(()=>done&&output.includes(player+' left the game'),'player exit');
        await consoleReply('list','There are 0 of a max of');
        await consoleReply('soilplugins channels','pending=0/1024 deferred=0/64 bytes=0/4194304');
        await consoleReply('save-all flush','Saved the game');
        const before=performance.now();
        await consoleReply('soilquietstop start','SoilQuietStop quiet period complete, requesting normal shutdown.');
        elapsedMs=Math.floor(performance.now()-before);
        stopSent=true;
    } finally {
        if(bot&&!leaving) {leaving=true;bot.end('cleanup')}
        if(child&&!closed) {
            if(!stopSent)say('stop');
            const timer=setTimeout(()=>{errors.push('shutdown timeout');child.kill()},95000);
            await exit;
            clearTimeout(timer);
        }
        fs.closeSync(fd);
        fs.writeFileSync(file('server.properties'),original);
        fs.unlinkSync(file(aliases));
    }
    assert.deepEqual(regular('server.properties'),original);
    assert.ok(!fs.existsSync(file(aliases)));
    assert.deepEqual(JSON.parse(regular('ops.json')),[]);
    inventory();
    assert.deepEqual(errors,[]);
    for (const marker of ['Soil placeholders unregistered','Soil plugin runtime closed','All dimensions are saved'])
        assert.ok(output.includes(marker),marker);
    assert.ok(!/\/ERROR\]|^SEVERE:|^Exception in thread|^Caused by:|^java\..*(Error|Exception):|Plugin async tasks still running after shutdown timeout|did not accept the stop command/m.test(output));
    const dispatches=output.split('quiet period complete, requesting normal shutdown.').length-1;
    const result={mode,handler:handler(mode),inventorySha256:receipt(mode),checks,
        playerStopRefused:true,drained:true,dispatches,elapsedMs,code};
    verify(result,mode);
    fs.writeFileSync(file('test-results/examples.json'),JSON.stringify(result,null,2)+'\n',{flag:'wx'});
    console.log('PASS',mode,'three examples without probes, states',checks.length,'dispatch after',elapsedMs,'ms');
}

// Run with a fresh, EULA-accepted "bridge" or "forgeperms" fixture from prepare.mjs.
// The built-in command must save and stop the server without a plugin or a helper stop.
import {spawn} from 'node:child_process';
import {createHash} from 'node:crypto';
import fs from 'node:fs';
import {createRequire} from 'node:module';
import net from 'node:net';
import path from 'node:path';
import {setTimeout as delay} from 'node:timers/promises';
import {gunzipSync} from 'node:zlib';
import {followTeleports} from '../../test/integration/teleport.mjs';

const requireClient=createRequire(new URL('../../test/integration/package.json',import.meta.url));
const host='127.0.0.1',player='SoilTester',prefix='Soil safe stop: ';
const forgePerms=process.argv[3]==='forgeperms';
const state=/Soil safe stop: (?:idle|waiting|already waiting|cancelled|rejected busy|saving|shutdown)\b/;
class CheckFailure extends Error {}
const check=(ok,label)=>{if(!ok)throw new CheckFailure(label)};
function plain(value) {
    if(typeof value==='string')return value;
    if(Array.isArray(value))return value.map(plain).join('');
    return value?(value.text||value.translate||'')+plain(value.with)+plain(value.extra):'';
}

async function run(folder) {
    const mc=requireClient('minecraft-protocol'),nbt=requireClient('prismarine-nbt');
    const root=fs.realpathSync(folder),file=name=>path.join(root,name);
    const exists=name=>fs.lstatSync(file(name),{throwIfNoEntry:false});
    function regular(name) {
        const info=exists(name);
        check(info?.isFile()&&info.nlink===1&&fs.realpathSync(file(name))===file(name),'fixture file '+name);
        return fs.readFileSync(file(name));
    }
    function inventory() {
        const jars={};
        const dirs=['mods','plugins','soil-libs'];
        if(forgePerms)dirs.push('plugins/PlaceholderAPI/expansions');
        for(const dir of dirs) {
            check(exists(dir)?.isDirectory(),'fixture directory '+dir);
            for(const name of fs.readdirSync(file(dir)).filter(n=>/\.jar$/i.test(n)).sort()) {
                const key=dir+'/'+name;
                jars[key]=createHash('sha256').update(regular(key)).digest('hex');
            }
        }
        return jars;
    }
    check(regular('.regionforge-test-only').toString().trim()==='Disposable test server.','disposable fixture marker');
    check(/^eula=true\s*$/m.test(regular('eula.txt').toString()),'fixture EULA');
    const original=regular('server.properties'),aliases='config/soil-permissions.properties';
    const config='world/serverconfig/forge-server.toml';
    check(exists('config')?.isDirectory(),'fixture config directory');
    for(const name of ['world','logs','ops.json','usercache.json','test-results',aliases])
        check(!exists(name),'fresh bridge fixture required');
    for(const key of ['server-ip='+host,'level-name=world','online-mode=true','enable-query=false','enable-rcon=false'])
        check(original.toString().split(/\r?\n/).includes(key),'original server properties');
    const jars=inventory(),keys=Object.keys(jars);
    if(forgePerms) {
        const locked=JSON.parse(fs.readFileSync(new URL('plugins.json',import.meta.url),'utf8'));
        for(const key of ['mods/LuckPerms-Forge-5.4.102.jar','plugins/PlaceholderAPI-2.11.6.jar',
            'plugins/Vault.jar','plugins/customjoinandquitmessages-1.8.0-b0.jar',
            'plugins/PlaceholderAPI/expansions/Expansion-Player-2.0.9.jar']) {
            const expected=locked.find(row=>row.name===path.basename(key));
            check(expected&&jars[key]===expected.sha256,'locked fixture '+key);
        }
    }
    check(keys.filter(k=>k.startsWith('plugins/')).length===(forgePerms?8:4)&&
        ['bukkit','interop','paper','spigot'].every(k=>jars['plugins/test-'+k+'.jar'])&&
        keys.filter(k=>k.startsWith('mods/')).length===(forgePerms?4:3)&&jars['mods/test-soilcheck.jar']&&
        keys.some(k=>k.startsWith('mods/soil-plugins-1.20.1-'))&&keys.some(k=>k.startsWith('mods/regionforge-1.20.1-')),
        'expected bridge witnesses and selected profile');
    const port=await new Promise((resolve,reject)=>{
        const listener=net.createServer();
        listener.once('error',reject);
        listener.listen(0,host,()=>{const p=listener.address().port;listener.close(()=>resolve(p))});
    });
    const props=fs.readFileSync(new URL('../../test/integration/server.properties',import.meta.url),'utf8')
        .replace('server-port=0','server-port='+port).replace('online-mode=true','online-mode=false')
        .replace('enforce-secure-profile=true','enforce-secure-profile=false');
    for(const key of ['server-ip='+host,'server-port='+port,'level-name=world','online-mode=false','enable-query=false','enable-rcon=false'])
        check(props.split(/\r?\n/).includes(key),'loopback-only test properties');

    fs.mkdirSync(file('test-results'));
    const fd=fs.openSync(file('test-results/safe-stop.log'),'wx');
    let child,exit,closed=false,code,output='',problem,sequence=0,saves=0;
    const clients=new Set(),checks=[];
    const interrupt=()=>{problem='interrupted'};
    process.once('SIGINT',interrupt);
    process.once('SIGTERM',interrupt);
    function send(line) {
        check(!closed&&child.stdin.writable,'server console closed');
        child.stdin.write(line+'\n');
    }
    async function wait(test,label,ms=20000) {
        const end=performance.now()+ms;
        while(!test()) {
            check(!problem&&!closed&&performance.now()<end,problem||label);
            await delay(20);
        }
    }
    async function command(line,expected,ms) {
        const from=output.length;
        send(line);
        await wait(()=>output.includes(expected,from),'console reply for '+line,ms);
        return output.slice(from);
    }
    const safe=(action,reply)=>command('soilsafestop '+action,prefix+reply);
    async function barrier(...lines) {
        const from=output.length,token='SOIL_SAFE_FENCE_'+(++sequence);
        for(const line of lines)send(line);
        await command('say '+token,'[Server] '+token);
        return output.slice(from);
    }
    async function start() {
        // Use a different persisted rule on each attempt. No harness-issued save-all:
        // a later shutdown save must not be able to satisfy this assertion.
        const value=70+(++saves);
        await barrier('gamerule playersSleepingPercentage '+value);
        const before=performance.now(),from=output.length;
        await command('soilsafestop start',prefix+'waiting',60000);
        const log=output.slice(from),saving=log.indexOf(prefix+'saving');
        check(saving>=0&&saving<log.indexOf(prefix+'waiting'),'saving before waiting');
        const bytes=gunzipSync(regular('world/level.dat'),{maxOutputLength:16*1024*1024});
        const rules=nbt.simplify(nbt.parseUncompressed(bytes,'big')).Data.GameRules;
        check(rules.playersSleepingPercentage===String(value),'automatic save on disk before waiting');
        return {before,from};
    }
    function connect(name) {
        const bot=mc.createClient({host,port,username:name,version:'1.20.1',auth:'offline',hideErrors:true});
        clients.add(bot);
        bot.once('end',()=>clients.delete(bot));
        return bot;
    }
    async function join() {
        const from=output.length,bot=connect(player),messages=[];
        let arrived=false,leaving=false;
        bot.on('error',()=>{if(!leaving)problem='player protocol error'});
        bot.on('end',()=>{if(!leaving)problem='unexpected player disconnect'});
        bot.on('system_chat',p=>{
            try { messages.push(plain(JSON.parse(p.content))); } catch { messages.push(String(p.content)); }
        });
        followTeleports(bot,()=>{arrived=true});
        await wait(()=>arrived&&messages.includes('WITNESS join '+player)&&output.includes('WITNESS login '+player,from),
            'player login',30000);
        async function leave() {
            const mark=output.length;
            leaving=true;
            bot.end('complete');
            await wait(()=>!clients.has(bot)&&output.includes('WITNESS quit '+player,mark),'player quit');
            await command('list','There are 0 of a max of');
        }
        return {bot,messages,leave};
    }
    async function sources({bot,messages}) {
        // Follow hidden commands with an allowed command on the same connection.
        // A missing translated error message alone proves nothing about authorization.
        const operators=()=>exists('ops.json')?JSON.parse(regular('ops.json')):[];
        for(const op of [false,true]) {
            if(op)await barrier('op '+player);
            check(op?operators().some(p=>p.name===player&&p.level===4):operators().length===0,'player permission fixture');
            const from=output.length,index=messages.length;
            for(const action of ['status','start','cancel']) {
                bot.chat('/soilsafestop '+action);
                await delay(350);
            }
            const token=op?'operator':'ordinary';
            bot.chat('/soilhello '+token);
            const proof='Hello '+player+' '+token+' online=1';
            await wait(()=>messages.slice(index).includes(proof),'authorized player control command');
            await barrier();
            check(!state.test(output.slice(from))&&!messages.slice(index).some(m=>state.test(m)),'player reached safe stop');
            checks.push(op?'operator denied':'non-operator denied');
        }
        const index=messages.length,as='execute as '+player+' run ';
        const log=await barrier(as+'say SOIL_SAFE_SELECTOR',...['status','start','cancel'].map(a=>as+'soilsafestop '+a));
        check(log.includes('SOIL_SAFE_SELECTOR')&&!state.test(log)&&!messages.slice(index).some(m=>state.test(m)),
            'execute as forwarding');
        checks.push('execute as denied');
        await barrier('deop '+player);
        check(operators().length===0,'temporary operator removed');
        await safe('status','idle');
        await safe('start','rejected busy');
        await safe('status','idle');
        checks.push('occupied server refused');
    }
    async function rejectedLogin() {
        const {from}=await start();
        const bot=connect('SoilRefused');
        let admitted=false,refused=false;
        bot.on('login',()=>{admitted=true});
        for(const event of ['disconnect','kick_disconnect','error','end'])bot.on(event,p=>{
            if(String(p?.message??JSON.stringify(p)).includes('Soil refused this login'))refused=true;
        });
        await wait(()=>!clients.has(bot)&&refused&&output.includes('WITNESS pre-login SoilRefused',from),
            'witness rejection before login');
        check(!admitted&&!output.includes('WITNESS login SoilRefused',from),'rejected player admitted');
        await wait(()=>output.includes(prefix+'cancelled',from),'pre-login cancellation');
        await safe('status','idle');
        checks.push('rejected login cancelled wait');
    }
    async function pendingConnection() {
        const {from}=await start();
        // Hold a connection before the Minecraft handshake, with no login event or online player.
        const socket=net.createConnection({host,port});
        let connected=false;
        socket.once('connect',()=>{connected=true});
        socket.on('error',()=>{problem='test connection error'});
        try {
            await wait(()=>connected&&output.includes(prefix+'cancelled',from),'connection cancellation');
            check(!output.includes('WITNESS pre-login',from),'unexpected pre-login during connection check');
            await safe('status','idle');
            await safe('start','rejected busy');
        } finally { socket.destroy(); }
        await barrier();
        checks.push('pending connection cancelled wait and blocked restart');
    }
    async function departedLogin() {
        const from=output.length,bot=connect('SoilDeparted');
        bot.on('error',()=>{});
        try {
            await wait(()=>output.includes('WITNESS pre-login SoilDeparted',from),'held async pre-login');
            bot.end('test disconnect');
            await wait(()=>!clients.has(bot),'disconnect during pre-login');
            await barrier();
            await safe('start','rejected busy (pre-login)');
        } finally { send('soilinterop releaseLogin'); }
        await wait(()=>output.includes('WITNESS pre-login released',from),'async listener released');
        await barrier();
        check(!output.includes('WITNESS login SoilDeparted',from),'departed client entered the world');
        checks.push('disconnected pre-login worker blocked restart');
    }
    let timing;
    try {
        fs.mkdirSync(file('world/serverconfig'),{recursive:true});
        const handler=forgePerms?'luckperms:permission_handler':'soilplugins:bridge';
        fs.writeFileSync(file(config),'[server]\npermissionHandler = "'+handler+'"\n',{flag:'wx'});
        fs.writeFileSync(file(aliases),'soil.mapped=soilcheck.granted\nsoil.missing=soilcheck.unknown\n',{flag:'wx'});
        fs.writeFileSync(file('server.properties'),props+'\nenable-command-block=false\nallow-flight=true\n');
        const win=process.platform==='win32',home=process.env.JAVA17_HOME||process.env.JAVA_HOME;
        const java=home?path.join(home,'bin',win?'java.exe':'java'):'java';
        child=spawn(java,['-Xms512m','-Xmx2304m','-XX:ActiveProcessorCount=5','-Duser.language=en','-Dfile.encoding=UTF-8',
            '-Dforge.disableUpdateChecker=true','-Dterminal.jline=false','-Dterminal.ansi=false',
            '-Dluckperms.auto-install-translations=false','-Dsoilcheck.safeStop=true',
            '@libraries/net/minecraftforge/forge/1.20.1-47.4.32/'+(win?'win':'unix')+'_args.txt','nogui'],
            {cwd:root,windowsHide:true,stdio:'pipe'});
        exit=new Promise(resolve=>child.once('close',n=>{closed=true;code=n;resolve()}));
        child.on('error',()=>{problem='server process error'});
        child.stdin.on('error',()=>{problem='server stdin error'});
        for(const stream of [child.stdout,child.stderr]) {
            stream.setEncoding('utf8');
            stream.on('data',text=>{output+=text;fs.writeSync(fd,text)});
        }
        await wait(()=>['Done (','WITNESS mod-to-plugin plugin:ready primary=true','WITNESS plugin-to-mod mod:ready',
            'Active Forge permission handler '+handler].every(s=>output.includes(s)),'Forge and bridge startup',180000);
        await command('soilplugins','failed=0');
        if(forgePerms)await command('lp info','Running LuckPerms v5.4.102');
        await safe('status','idle');
        const first=await join();
        await sources(first);
        await first.leave();
        await start();
        await safe('start','already waiting');
        const forwarded=await command('soilhello checkSafeStop','WITNESS safe stop plugin dispatch denied');
        check(!state.test(forwarded),'plugin console forwarding');
        checks.push('plugin console forwarding denied');
        check(!state.test(await barrier('execute run soilsafestop cancel')),'forwarded console cancellation');
        await safe('status','waiting');
        await safe('cancel','cancelled');
        await safe('status','idle');
        checks.push('duplicate start and manual cancellation');
        await rejectedLogin();
        await pendingConnection();
        await departedLogin();
        const reconnect=await start();
        const second=await join();
        await wait(()=>output.includes(prefix+'cancelled',reconnect.from),'player login cancellation');
        await safe('status','idle');
        if(forgePerms) {
            const node='soilplugins.bukkit.soil.secret';
            await command('lp user '+player+' permission set '+node+' true','Set '+node+' to true');
            await command('lp user '+player+' permission unset '+node,'Unset '+node);
            checks.push('Forge LuckPerms 5.4.102 permission refresh before logout');
        }
        await second.leave();
        checks.push('admitted login cancelled wait');
        const final=await start();
        const held=output.length;
        await command('soilhello checkSafeStop hold','WITNESS stop worker entered');
        const waiting=performance.now();
        await wait(()=>output.includes('WITNESS stop 65 ticks',held)&&performance.now()-waiting>=3100,
            'held worker survived both quiet thresholds');
        await safe('status','waiting');
        check(!output.includes(prefix+'shutdown',final.from),'shutdown during managed async work');
        await command('soilhello checkSafeStop release','WITNESS stop owner returned');
        await wait(()=>output.includes(prefix+'shutdown',final.from),'timed shutdown',50000);
        const observedMs=Math.floor(performance.now()-final.before);
        await wait(()=>closed,'normal server shutdown',120000);
        const match=/Soil safe stop: shutdown ticks=(\d+) elapsedMs=(\d+)\b/.exec(output.slice(final.from));
        check(match&&Number(match[1])>=60&&Number(match[2])>=3000&&Number(match[2])<45000&&observedMs>=3000,
            'quiet period duration');
        const handoff=output.slice(held);
        const heldId=/WITNESS stop worker id=([1-9][0-9]*)\r?$/m.exec(handoff);
        const status=/Soil safe stop: waiting ticks=(\d+) elapsedMs=(\d+) snapshot=running taskId=([1-9][0-9]*) kind=BUKKIT\r?$/m.exec(handoff);
        check(heldId && status && heldId[1]===status[3] && Number(status[3])<=2147483647 &&
            Number.isSafeInteger(Number(status[1])) && Number(status[1])>=65 && Number(status[1])<=Number(match[1]) &&
            Number(status[2])>=3100 && Number(status[2])<=Number(match[2]),'held worker snapshot');
        const markers=['WITNESS stop worker id=','WITNESS stop worker entered','WITNESS stop 65 ticks',prefix+'waiting','WITNESS stop worker released',
            'WITNESS stop owner returned',prefix+'shutdown','WITNESS disable','Soil plugin runtime closed'];
        let seen=-1;
        for(const marker of markers){
            const at=handoff.indexOf(marker);
            check(at>seen&&at===handoff.lastIndexOf(marker),'order and uniqueness of '+marker);
            seen=at;
        }
        check(Number(match[1])>=65,'owner handoff before shutdown');
        checks.push('managed worker and one owner return before shutdown');
        timing={ticks:Number(match[1]),elapsedMs:Number(match[2]),observedMs};
    } finally {
        for(const client of clients)client.end('cleanup');
        if(child&&!closed) {
            // Only a failed run can get here. Never supply a second stop after dispatch.
            if(!output.includes(prefix+'shutdown')&&child.stdin.writable)child.stdin.write('stop\n');
            const timer=setTimeout(()=>{problem='shutdown timeout';child.kill()},90000);
            await exit;
            clearTimeout(timer);
        }
        process.removeListener('SIGINT',interrupt);
        process.removeListener('SIGTERM',interrupt);
        fs.closeSync(fd);
        fs.writeFileSync(file('server.properties'),original);
        for(const name of [config,aliases,'ops.json'])if(exists(name))fs.unlinkSync(file(name));
    }
    check(!problem&&code===0,'clean JVM exit');
    check(regular('server.properties').equals(original)&&!exists(aliases)&&!exists(config)&&!exists('ops.json'),
        'restore original fixture configuration');
    check(JSON.stringify(inventory())===JSON.stringify(jars),'fixture JAR inventory unchanged');
    check(output.split(prefix+'saving').length-1===saves&&output.split(prefix+'shutdown').length===2&&
        output.split(prefix+'cancelled').length-1===saves-1&&!output.includes(prefix+'cancelled timeout')&&
        output.split('Stopping server').length===2&&output.indexOf('Stopping server')>output.indexOf(prefix+'shutdown'),
        'one native stop and one save per accepted start');
    for(const marker of ['WITNESS disable','Soil plugin runtime closed','All dimensions are saved'])
        check(output.includes(marker),'shutdown marker '+marker);
    check(!/\/(?:ERROR|FATAL)\]|^SEVERE:|^Exception in thread|^Caused by:|^java\..*(Error|Exception):|IllegalPluginAccessException|Plugin async tasks still running after shutdown timeout|slow shutdown|did not accept the stop command/m.test(output),
        'unexpected server errors');
    checks.push('automatic saves verified','one native shutdown');
    const summary={checks,saves,dispatches:1,...timing,code};
    fs.writeFileSync(file('test-results/safe-stop.json'),JSON.stringify(summary,null,2)+'\n',{flag:'wx'});
    console.log('PASS Forge soilsafestop',JSON.stringify(summary));
}

if(process.argv.length!==3&&!(process.argv.length===4&&forgePerms))
    throw Error('node plugin-bridge/test/safe-stop.mjs <fresh fixture> [forgeperms]');
try { await run(process.argv[2]); }
catch(error) {
    // Never echo raw logs, client packets, paths or chat in diagnostics.
    console.error('FAIL Forge soilsafestop',error instanceof CheckFailure?error.message:'fixture or runtime error');
    process.exitCode=1;
}

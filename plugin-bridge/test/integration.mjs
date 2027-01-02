// Only run against a disposable server from test/integration/prepare.mjs.
import assert from 'node:assert/strict';
import {spawn} from 'node:child_process';
import crypto from 'node:crypto';
import fs from 'node:fs';
import net from 'node:net';
import path from 'node:path';
import {createRequire} from 'node:module';
import {setTimeout as delay} from 'node:timers/promises';
import {followTeleports} from '../../test/integration/teleport.mjs';
import {verifyAudience} from './viewer-proof.mjs';
import {verifyRegistry,storedItems,verifySealedLoot,verifyEditedContainers} from './registry-proof.mjs';
import {verifyInteractions} from './interaction-proof.mjs';
import {exerciseGui,verifyGui} from './gui-proof.mjs';
import {exerciseNativeChest,verifyNativeChest} from './native-chest-proof.mjs';
import {exerciseNativeViewers,verifyNativeViewers} from './native-viewers-proof.mjs';
import {exerciseHopperMove,verifyHopperMove} from './hopper-move-proof.mjs';
import {exerciseHopperPickup,verifyHopperPickup} from './hopper-pickup-proof.mjs';
import {exerciseBucket,verifyBucket} from './bucket-proof.mjs';
import {exerciseEntityUse,verifyEntityUse} from './entity-use-proof.mjs';
import {exerciseMove,verifyMove} from './move-proof.mjs';
import {exerciseMenuClose,verifyMenuClose} from './menu-close-proof.mjs';
import {exerciseSharedMenu,verifySharedMenu} from './shared-menu-proof.mjs';
import {exerciseSleep,verifySleep} from './sleep-proof.mjs';
import {exerciseRespawn,verifyRespawn,observeAudienceCommands,verifyAudienceLogin} from './respawn-proof.mjs';
import {exerciseMenuReentry,verifyMenuReentry} from './menu-reentry-proof.mjs';
import {exerciseBlockCallbacks,verifyBlockCallbacks} from './block-callback-proof.mjs';
import {exerciseBreakDrops,verifyBreakDrops} from './break-drops-proof.mjs';
import {exercisePickup,verifyPickup} from './pickup-proof.mjs';
import {exerciseForgePickup,verifyForgePickup} from './pickup-forge-proof.mjs';
import {exerciseDrop,verifyDrop} from './drop-proof.mjs';
import {exerciseSwap,verifySwap} from './swap-proof.mjs';
import {exerciseForgeHands,verifyForgeHands} from './forge-hands-proof.mjs';
import {exerciseHeld,verifyHeld} from './held-proof.mjs';
import {exerciseHeldForge,verifyHeldForge} from './held-forge-proof.mjs';
import {exerciseCommandTree,verifyCommandTree} from './command-tree-proof.mjs';
import {exerciseCommandPermission,verifyCommandPermission} from './command-permission-proof.mjs';
import {exerciseDimensionCommands,verifyDimensionCommands} from './dimension-command-proof.mjs';
import {exerciseSlashCommand,verifySlashCommand} from './slash-command-proof.mjs';
import {exerciseExperience,verifyExperience} from './experience-proof.mjs';
import {observeCommandRefresh,exerciseCommandRefresh,verifyCommandRefresh} from './command-refresh-proof.mjs';
import {readEvents,verifyEvents} from './event-proof.mjs';
import {exerciseBlockChanges,verifyBlockChanges} from './block-change-proof.mjs';
import {exerciseMenuPreview,verifyMenuPreview} from './menu-preview-proof.mjs';
import {openTestSave} from '../../test/integration/anvil.mjs';

// Reuse the core test suite's locked client instead of requiring a global install.
const mc=createRequire(new URL('../../test/integration/package.json',import.meta.url))('minecraft-protocol');
const [dirArg,mode='bridge',run='test',phase='normal']=process.argv.slice(2);
const paced=phase==='paced-denial'&&mode==='bridge';
assert.ok(phase==='normal'||paced||(['forgeperms','luckperms'].includes(mode)&&['group-store','group-restore'].includes(phase)));
assert.ok(['bridge','default','external','regional','common','luckperms','forgeperms','worldedit','extras'].includes(mode));
assert.match(run,/^[A-Za-z0-9_-]{1,64}$/);
const dir=fs.realpathSync(dirArg);
const file=name=>path.join(dir,name);
const read=name=>fs.readFileSync(file(name),'utf8');
assert.equal(read('.regionforge-test-only').trim(),'Disposable test server.');
assert.match(read('eula.txt'),/^eula=true\s*$/m);
assert.ok(fs.existsSync(file('mods/test-soilcheck.jar')));
function inventory() {
    const hashes={};
    for (const folder of ['mods','plugins','plugins/PlaceholderAPI/expansions','soil-libs']) {
        if (!fs.existsSync(file(folder))) continue;
        for (const name of fs.readdirSync(file(folder)).filter(n=>n.endsWith('.jar')).sort()) {
            const key=folder+'/'+name;
            hashes[key]=crypto.createHash('sha256').update(fs.readFileSync(file(key))).digest('hex');
        }
    }
    return hashes;
}
const installed=inventory();
const quiet=Boolean(installed['plugins/soilquietstop-plugin.jar']);
if (quiet) assert.ok(mode==='forgeperms'&&phase==='normal');
let quietStop,asyncChunks,viewerTrace,guiProof,menuCloseProof,sharedMenuProof,reentryProof,blockChangeProof,menuPreview;
let nativeChestProof,nativeViewersProof;
let hopperMoveProof,hopperPickupProof,bucketProof,entityUseProof,moveProof;
let blockCallbackProof,breakDropsProof,pickupProof,forgePickupProof,sleepProof,sessionExitProof,respawnProof,permissionSessionProof;
let dropProof,swapProof,forgeHandsProof,heldProof,heldForgeProof,commandTreeProof,commandRefreshProof,eventProof;
let slashCommandProof,experienceProof,commandSourceProof,commandPermissionProof,dimensionCommandProof,cloneCommandProof;
const display=Boolean(installed['plugins/soilplaceholders-plugin.jar']);
const displayChecks=[];
if (display) assert.ok(['group-store','group-restore'].includes(phase),'Use a permission group phase');
const original=read('server.properties');
assert.match(original,/^server-ip=127\.0\.0\.1\r?$/m);
assert.match(original,/^level-name=world\r?$/m);
const config='world/serverconfig/forge-server.toml';
const aliases='config/soil-permissions.properties';
const oldFile=name=>fs.existsSync(file(name)) ? read(name) : undefined;
const oldConfig=oldFile(config),oldAliases=oldFile(aliases),oldOps=oldFile('ops.json');
const loginConfig='config/regionforge.properties';
let previousLoginConfig,pacing;
if (paced) {
    assert.ok(fs.lstatSync(file('config')).isDirectory());
    const stat=fs.lstatSync(file(loginConfig),{throwIfNoEntry:false});
    if (stat) {
        assert.ok(stat.isFile()&&stat.nlink===1);
        previousLoginConfig=fs.readFileSync(file(loginConfig));
    }
}
// Offline UUID of the fixed, isolated protocol client used by this test.
const testPlayer='5bdfd81d-9077-31af-9659-2b9583d43cf0';
const playerFile=file('world/playerdata/'+testPlayer+'.dat');
const playerDigest=()=>crypto.createHash('sha256').update(fs.readFileSync(playerFile)).digest('hex');
const returning=fs.existsSync(playerFile);
const nativeProbe=mode==='bridge'&&!paced;
let loadedPlayerSha256;
if (nativeProbe && ['first','initial','returning','restart'].includes(run))
    assert.equal(returning,run==='returning'||run==='restart','bridge phase does not match player save');
// The second pass clears the fixture inventory. Never consume a failed or changed first save.
if (nativeProbe && returning) {
    loadedPlayerSha256=playerDigest();
    const name=run==='restart'?'initial':run==='returning'?'first':null;
    const receipts=name?['plugin-'+name+'.json']:fs.readdirSync(file('test-results'))
        .filter(n=>/^plugin-[A-Za-z0-9_-]{1,64}\.json$/.test(n));
    const matches=receipts.map(n=>JSON.parse(read('test-results/'+n)))
        .filter(r=>r.mode==='bridge'&&r.returning===false&&r.savedPlayerSha256===loadedPlayerSha256);
    assert.equal(matches.length,1,'expected one first-pass receipt matching this player save');
    const first=matches[0];
    assert.deepEqual([first.mode,first.phase,first.returning,first.code,first.errors,first.bad,first.reason],
        ['bridge','normal',false,0,[],[],undefined],'need a clean first pass');
    assert.deepEqual(first.sha256,installed,'different test installation');
}
assert.ok(!oldOps||!JSON.parse(oldOps).some(o=>o.name?.toLowerCase()==='soiltester'),'test user must start without op');
const restore=(name,contents)=>{
    if (contents!==undefined) fs.writeFileSync(file(name),contents);
    else if (fs.existsSync(file(name))) fs.unlinkSync(file(name));
};
const port=await new Promise((resolve,reject)=>{
    const listener=net.createServer();
    listener.once('error',reject);
    listener.listen(0,'127.0.0.1',()=>{const n=listener.address().port;listener.close(()=>resolve(n))});
});
const props=fs.readFileSync(new URL('../../test/integration/server.properties',import.meta.url),'utf8')
    .replace('server-port=0','server-port='+port).replace('online-mode=true','online-mode=false')
    .replace('enforce-secure-profile=true','enforce-secure-profile=false');
assert.match(props,/^server-ip=127\.0\.0\.1\r?$/m);
fs.mkdirSync(file('test-results'),{recursive:true});
const base='test-results/plugin-'+run;
const logfd=fs.openSync(file(base+'.log'),'wx');
const handler=mode==='default'?'forge:default_handler':mode==='external'?'soilcheck:external':
    mode==='forgeperms'?'luckperms:permission_handler':'soilplugins:bridge';
const mark=[];
let child,bot,exit,closed=false,leaving=false,connection='',serverLog='',status,code=-1,clickWindows;
const chat=[],errors=[],positions=[],tabs=[],playerChat=[];
const java=process.env.JAVA_HOME?path.join(process.env.JAVA_HOME,'bin',process.platform==='win32'?'java.exe':'java'):'java';
const say=command=>{assert.ok(!closed,'server exited');child.stdin.write(command+'\n')};
async function until(fn,what,limit=15000,record=true) {
    const end=Date.now()+limit;
    while (!fn()) {
        if (closed || errors.length || Date.now()>end) throw Error(what+': '+JSON.stringify({closed,errors,chat:chat.slice(-8),connection}));
        await delay(35);
    }
    if (record) mark.push(what);
}
const see=(line,timeout)=>until(()=>serverLog.includes(line),line,timeout);
const message=line=>until(()=>chat.some(c=>c.text.includes(line)),line);
function plain(value) {
    if (typeof value==='string') return value;
    if (Array.isArray(value)) return value.map(plain).join('');
    if (!value) return '';
    return (value.text||value.translate||'')+plain(value.with)+plain(value.extra);
}
// Respect vanilla's shared chat/command spam budget. A short initial burst is
// followed by at most one packet per 1.15 s. No server-side exemptions.
let nextSlot=0;
async function sendLine(text) {
    const now=Date.now();
    const slot=Math.max(now-5*1150,nextSlot);
    if (slot>now) await delay(slot-now);
    nextSlot=slot+1150;
    bot.chat(text);
    await delay(180);
}
async function send(command) { await sendLine('/'+command); }
async function freshReply(command,expected) {
    const start=chat.length;
    await send(command);
    await until(()=>chat.slice(start).some(c=>c.text.includes(expected)),expected);
}
function sessionExitEvents(log) {
    return [...log.matchAll(/^(?:INFO: |\[\d\d:\d\d:\d\d\] \[Server thread\/(?:INFO|ERROR)\] \[SoilCheck\/\]: )(WITNESS session exit (?:armed|replaced)|SOIL_SESSION_EXIT_[^\r\n]+)\r?$/gm)].map(m=>m[1]);
}
function commandSourceEvents(log) {
    return [...log.matchAll(/^\[\d\d:\d\d:\d\d\] \[Server thread\/(?:INFO|ERROR)\] \[SoilCheck\/\]: (SOIL_COMMAND_SOURCE_[^\r\n]+)\r?$/gm)].map(m=>m[1]);
}
// Prove recipient selection at the protocol boundary. The final public line
// is a per-sender ordering barrier, including for messages that were dropped.
async function checkChatViewers() {
    const systemStart=chat.length,soloStart=serverLog.length,initial=playerChat.length;
    // While only the sender is online, both rebuilding the set and applying
    // an idempotent filter must exclude the console. The final packet fences
    // three distinct overlong shared-message paths on the same chat chain.
    for(const msg of ['solo-reset','large-bukkit','large-paper','large-direct','solo-filter'])
        await sendLine('soil-chat-'+msg);
    await until(()=>playerChat.some(p=>p.raw==='soil-chat-solo-filter'),'solo chat fence',15000,false);
    assert.deepEqual(playerChat.slice(initial).filter(p=>p.raw.startsWith('soil-chat-')).map(p=>[p.raw,p.display]),
        ['soil-chat-solo-reset','soil-chat-solo-filter'].map(s=>[s,s]));
    assert.doesNotMatch(serverLog.slice(soloStart),/soil-chat-(?:solo-|large-)|Oversized (?:Bukkit|Paper|direct)/);
    mark.push('solo recipient reset and unchanged filter excluded console');
    mark.push('oversized Bukkit, Paper and private changes stopped before delivery');
    const index=playerChat.length,logStart=serverLog.length;
    const spectator=mc.createClient({host:'127.0.0.1',port,username:'SoilAudience',version:'1.20.1',auth:'offline',hideErrors:true});
    const first=observeAudienceCommands(spectator);
    let closing=false,ended=false,ready=false;
    const received=[],system=[];
    spectator.on('error',e=>{if(!closing)errors.push(e.message)});
    spectator.on('end',()=>{ended=true;if(!closing)errors.push('observer disconnected')});
    spectator.on('system_chat',p=>system.push(p.content));
    spectator.on('player_chat',p=>received.push(chatLine(p)));
    followTeleports(spectator,()=>{ready=true});
    try {
        await until(()=>ready&&serverLog.slice(logStart).includes('WITNESS login SoilAudience'),
            'connected chat observer',30000,false);
        // Identical input from two sessions must retain distinct private recipients.
        spectator.chat('soil-chat-render-private');
        for (const msg of ['only-me','only-console','bukkit-private','reopen','foreign','no-viewers',
                'render','render-private','render-failure','render-null','render-large','everyone']) await sendLine('soil-chat-'+msg);
        await until(()=>[received,playerChat].every(lines=>lines.some(p=>p.raw==='soil-chat-everyone'))&&
            received.some(p=>p.raw==='soil-chat-render-private')&&
            serverLog.slice(logStart).includes('soil-chat-everyone'),'chat delivery fence',15000,false);
        const log=serverLog.slice(logStart);
        const packets=lines=>lines.filter(p=>p.raw.startsWith('soil-chat-')).map(p=>[p.raw,p.display]);
        const publicLine=['soil-chat-everyone','soil-chat-everyone'];
        assert.deepEqual(packets(playerChat.slice(index)),[
            ['soil-chat-only-me','soil-chat-only-me'],['soil-chat-bukkit-private','soil-chat-bukkit-private'],
            ['soil-chat-render','View-SoilTester soil-chat-render'],['soil-chat-render-private','Private SoilTester'],publicLine]);
        const seen=packets(received);
        // The two senders use independent ordered chat chains.
        assert.deepEqual(seen.filter(([raw])=>raw==='soil-chat-render-private'),
            [['soil-chat-render-private','Private SoilAudience']]);
        assert.deepEqual(seen.filter(([raw])=>raw!=='soil-chat-render-private'),
            [['soil-chat-render','View-SoilAudience soil-chat-render'],publicLine]);
        assert.doesNotMatch(system.concat(chat.slice(systemStart).map(p=>p.text)).join('\n'),/soil-chat-|Private Soil|View-Soil/);
        assert.equal((log.match(/soil-chat-only-console/g)||[]).length,1);
        assert.equal((log.match(/View-console soil-chat-render/g)||[]).length,1);
        assert.doesNotMatch(log,/soil-chat-(?:only-me|bukkit-private|reopen|foreign|no-viewers|render-private)|Private Soil|View-Soil/);
        assert.doesNotMatch(log,/soil-chat-render-(?:failure|null|large)|Incomplete audience/);
        mark.push('two-player Paper audience, renderer and console isolation');
        verifyAudienceLogin(first);
        mark.push('broken and oversized renderer discarded before delivery, next message arrived');
        sharedMenuProof=await exerciseSharedMenu({bot,peer:spectator,say,send,until,chat,plain,log:()=>serverLog});
        sleepProof=await exerciseSleep({peer:spectator,say,send,until,chat,log:()=>serverLog});
        nativeViewersProof=await exerciseNativeViewers({bot,peer:spectator,say,send,until,plain,log:()=>serverLog});
        async function samplePermissions(stage,marker) {
            const start=serverLog.length;
            say('soilpermprobe '+stage);
            await until(()=>serverLog.slice(start).includes('SOIL_PERMISSION_'+marker+' owner='),
                'Forge permissions '+marker,12000,false);
        }
        await samplePermissions('keep','KEEP');
        respawnProof=await exerciseRespawn({peer:spectator,say,send,until,chat,log:()=>serverLog});
        await samplePermissions('keep','RESPAWN');
        await send('soilinterop sessionexit');
        await until(()=>serverLog.slice(logStart).includes('WITNESS session exit armed'),'arm late logout',12000,false);
        // Keep the old private render pending until the same UUID has a new connection.
        await sendLine('soil-chat-held');
        await until(()=>serverLog.slice(logStart).includes('WITNESS holding private renderer'),'hold audience',12000,false);
        closing=true;
        spectator.end('switch connection');
        await until(()=>ended&&serverLog.slice(logStart).includes('WITNESS quit SoilAudience'),'original observer quit',15000,false);
        await samplePermissions('left','LEFT');
        const retryStart=serverLog.length;
        const next=mc.createClient({host:'127.0.0.1',port,username:'SoilAudience',version:'1.20.1',auth:'offline',hideErrors:true});
        const rejoined=observeAudienceCommands(next);
        const fresh=[];
        let online=false,stopping=false,gone=false;
        next.on('error',e=>{if(!stopping)errors.push(e.message)});
        next.on('end',()=>{gone=true;if(!stopping)errors.push('new observer disconnected')});
        next.on('player_chat',p=>fresh.push(chatLine(p)));
        next.on('system_chat',p=>system.push(p.content));
        followTeleports(next,()=>{online=true});
        try {
            await until(()=>online&&serverLog.slice(retryStart).includes('WITNESS private renderer resumed'),
                'replacement connection joined',20000,false);
            await samplePermissions('check','CHECK');
            await sendLine('soil-chat-resumed');
            await until(()=>[fresh,playerChat].every(lines=>lines.some(p=>p.raw==='soil-chat-resumed'))&&
                serverLog.slice(retryStart).includes('soil-chat-resumed'),'new chat fence',15000,false);
        } finally {
            stopping=true;
            if(!gone)next.end('verified');
        }
        await until(()=>gone&&serverLog.slice(retryStart).includes('WITNESS quit SoilAudience'),
            'replacement observer quit',15000,false);
        sessionExitProof=sessionExitEvents(serverLog);
        respawnProof.commands.connections={first,rejoined};
        commandSourceProof=commandSourceEvents(serverLog);
        const copies=system.concat(chat.slice(systemStart).map(p=>p.text))
            .filter(line=>/soil-chat-|Private Soil|View-Soil|Previous session only|Incomplete audience|Oversized (?:Bukkit|Paper|direct)/.test(line)).length;
        viewerTrace={observer:packets(received),replacement:packets(fresh),systemCopies:copies};
        verifyAudience(viewerTrace,playerChat,serverLog);
        mark.push('previous player could not observe a new session attachment');
        mark.push('pending private render excluded the same account after reconnect');
    } finally {
        closing=true;
        if (!ended) spectator.end('complete');
    }
    await until(()=>ended&&serverLog.slice(logStart).includes('WITNESS quit SoilAudience'),
        'observer removed',15000,false);
}
function chatLine(p) {
    return {raw:p.plainMessage,display:p.unsignedChatContent?plain(JSON.parse(p.unsignedChatContent)):p.plainMessage};
}
// Only the disposable bridge witness registers the extra item, block and capability.
// Reuse one datapack across both JVMs to verify reload and persisted tag bindings.
const tagBefore=returning?'dirt':'stone',tagAfter=returning?'stone':'dirt';
const tagFolder='world/datapacks/soilcheck/data/soilcheck/tags/blocks';
const tagFile=tagFolder+'/fixture.json';
const tagBody=key=>JSON.stringify({replace:true,values:['minecraft:'+key,'soilcheck:probe_block']})+'\n';
function prepareTags() {
    if (!returning) {
        fs.mkdirSync(file(tagFolder),{recursive:true});
        fs.writeFileSync(file('world/datapacks/soilcheck/pack.mcmeta'),JSON.stringify({
            pack:{pack_format:15,description:'Soil registry test only'}
        })+'\n',{flag:'wx'});
        fs.writeFileSync(file(tagFile),tagBody(tagBefore),{flag:'wx'});
    }
    assert.equal(fs.realpathSync(file(tagFile)),file(tagFile));
    assert.equal(fs.lstatSync(file(tagFile)).nlink,1);
    assert.equal(read(tagFile),tagBody(tagBefore));
}
async function checkTags() {
    const at='4 82 3';
    say('setblock '+at+' minecraft:'+tagBefore);
    say('execute if block '+at+' #soilcheck:fixture run say SOIL_TAG_BEFORE');
    await see('SOIL_TAG_BEFORE');
    await freshReply('soilinterop tags '+tagBefore,'WITNESS bound registry tag '+tagBefore);
    say('setblock '+at+' minecraft:'+tagAfter);
    assert.equal(read(tagFile),tagBody(tagBefore));
    fs.writeFileSync(file(tagFile),tagBody(tagAfter));
    say('reload');
    const end=Date.now()+45000;
    while (!serverLog.includes('SOIL_TAG_AFTER')) {
        assert.ok(!closed && Date.now()<end,'Native tag rebind timed out');
        say('execute if block '+at+' #soilcheck:fixture run say SOIL_TAG_AFTER');
        await delay(250);
    }
    mark.push('SOIL_TAG_AFTER');
    await freshReply('soilinterop tags '+tagAfter,'WITNESS bound registry tag '+tagAfter);
}
const sealedTag='{LootTable:"minecraft:chests/simple_dungeon",LootTableSeed:137L}';
const sealedAt=(pos,facing)=>'block '+pos+' minecraft:barrel[facing='+facing+'] if data block '+pos+' '+sealedTag+
    ' unless data block '+pos+' Items';
async function nativeStacks(token) {
    const facing=returning && token!=='SOIL_NATIVE_RESTORED'?'west':'east';
    const predicates={
        gear:'data entity SoilTester Inventory[{Slot:8b,id:"soilcheck:gear",Count:7b,tag:{probe:42}}]',
        brick:'data entity SoilTester Inventory[{Slot:7b,id:"minecraft:brick",Count:6b}]',
        caps:'data entity SoilTester Inventory[{Slot:7b,ForgeCaps:{"soilcheck:probe":{value:913}}}]',
        block:'block 3 82 3 soilcheck:probe_block',
        feather:'data entity SoilTester Inventory[{Slot:6b,id:"minecraft:feather",Count:4b}]',
        ordinary:'block 11 82 3 minecraft:glass',
        attached:'block 9 82 3 minecraft:chest if data block 9 82 3 Items[{Slot:3b,id:"minecraft:brick",Count:2b}]',
        chest:'block 5 82 3 minecraft:chest[facing='+facing+'] if data block 5 82 3 Items[{Slot:5b,id:"soilcheck:gear",Count:9b,tag:{probe:51}}]',
        sealed:sealedAt('13 82 3',facing)
    };
    for (const [key,query] of Object.entries(predicates)) say('execute if '+query+' run say '+token+'_'+key);
    for (const key of Object.keys(predicates))
        await until(()=>serverLog.includes(token+'_'+key),token+'_'+key,15000,false);
    mark.push(token);
}
async function main() {
    if (paced) fs.writeFileSync(file(loginConfig),Buffer.concat([previousLoginConfig||Buffer.alloc(0),
        Buffer.from('\nlogin-approvals-per-tick=1\n')]));
    fs.writeFileSync(file('server.properties'),props+'\nenable-command-block=false\nallow-flight=true\ngamemode=creative\n');
    fs.mkdirSync(file('world/serverconfig'),{recursive:true});
    if (nativeProbe) prepareTags();
    let conf=oldConfig||'[server]\npermissionHandler = "forge:default_handler"\n';
    conf=conf.replace(/permissionHandler\s*=\s*"[^"]*"/,'permissionHandler = "'+handler+'"');
    assert.ok(conf.includes(handler));
    fs.writeFileSync(file(config),conf);
    fs.writeFileSync(file(aliases),'soil.mapped=soilcheck.granted\nsoil.missing=soilcheck.unknown\n');
    const args=['-Xms512m','-Xmx2304m','-XX:ActiveProcessorCount=5','-Duser.language=en','-Dfile.encoding=UTF-8',
        '-Dluckperms.auto-install-translations=false',
        '@libraries/net/minecraftforge/forge/1.20.1-47.4.32/'+(process.platform==='win32'?'win_args.txt':'unix_args.txt'),'nogui'];
    if (nativeProbe || mode==='worldedit') args.unshift('-Dsoilcheck.registry=true');
    if (nativeProbe) args.unshift('-Dsoilcheck.clicks=true');
    if (mode==='worldedit'||mode==='extras') args.unshift('-Dworldedit.bukkit.adapter=dev.soil.worldedit.SoilAdapter');
    child=spawn(java,args,{cwd:dir,windowsHide:true,stdio:['pipe','pipe','pipe']});
    let logFailed=false;
    const append=chunk=>{
        serverLog+=chunk.toString('utf8');
        if (logFailed) return;
        try { assert.equal(fs.writeSync(logfd,chunk),chunk.length,'short server log write'); }
        catch(e) { logFailed=true;errors.push('server log: '+e.message); }
    };
    child.stdout.on('data',append);
    child.stderr.on('data',append);
    child.stdin.on('error',e=>{if (!leaving) errors.push(e.message)});
    exit=new Promise(resolve=>{
        child.on('error',e=>errors.push(e.message));
        child.once('close',n=>{code=n;closed=true;resolve()});
    });
    await see('Done (',120000);
    await see('WITNESS mod-to-plugin plugin:ready primary=true',25000);
    await see('WITNESS plugin-to-mod mod:ready');
    if (nativeProbe) await see('WITNESS transitive dependency SoilWelcome');
    await see('Active Forge permission handler '+handler);
    if (display) await see('Soil placeholders active, aliases=4');
    await see('WITNESS async-to-owner');
    await see('WITNESS paper global');
    await see('WITNESS three');
    say('soilplugins');
    say('soilplugins channels');
    say('soilplugins nodes soil.');
    say('soilplugins nodes soilcheck.');
    await see('WITNESS discovered mod channel and permission links');
    await see('WITNESS discovered plugin channel and exported node');
    await see('MAPPED plugin=soil.mapped forge=soilcheck.granted');
    await see('UNRESOLVED plugin=soil.missing forge=soilcheck.unknown');
    await see('EXPORTED plugin=soilcheck.exported forge=soilplugins.bukkit.soilcheck.exported');
    await see('Soil channels=');
    await see('mod:soilcheck/echo');
    await see('plugin:soilinterop/reply');
    say('soilhello rehearsal');
    say('soiladmincheck');
    await see('Hello CONSOLE rehearsal online=0');
    await see('WITNESS admin CONSOLE');
    if (nativeProbe) eventProof={initial:await readEvents({say,until,log:()=>serverLog},true)};
    bot=mc.createClient({host:'127.0.0.1',port,username:'SoilTester',version:'1.20.1',auth:'offline',hideErrors:true});
    const refreshObserver=nativeProbe && observeCommandRefresh(bot);
    bot.on('error',e=>{if(!leaving)errors.push(e.message)});
    bot.on('end',reason=>{connection=String(reason);if(!leaving)errors.push('disconnected')});
    bot.on('kick_disconnect',p=>{connection=JSON.stringify(p)});
    bot.on('system_chat',p=>{
        let text;
        try {text=plain(JSON.parse(p.content))} catch {text=p.content}
        chat.push({text,overlay:p.isActionBar});
    });
    bot.on('player_chat',p=>{
        playerChat.push(chatLine(p));
    });
    bot.on('tab_complete',p=>tabs.push(p));
    followTeleports(bot,p=>positions.push(p));
    await until(()=>positions.length,'vanilla login',30000);
    await see('WITNESS pre-login SoilTester');
    await see('WITNESS login SoilTester');
    await message('WITNESS join SoilTester');
    await message('WITNESS adventure SoilTester');
    if (nativeProbe) commandRefreshProof=await exerciseCommandRefresh({
        observer:refreshObserver,say,send,chat,until,log:()=>serverLog,read
    });
    if (nativeProbe) experienceProof=await exerciseExperience({bot,say,send,until,chat,log:()=>serverLog});
    if (nativeProbe) commandPermissionProof=await exerciseCommandPermission({bot,say,send,chat,until,log:()=>serverLog});
    await until(()=>chat.some(p=>p.overlay&&p.text.includes('WITNESS actionbar')),'Paper actionbar');
    if (phase==='group-restore') {
        await message('WITNESS alias=false direct=false unresolved=false');
        await groupPermissions(true);
    } else await message('WITNESS alias=true direct=true unresolved=false');
    const protectedFrom=chat.length;
    say('soilplugins permission SoilTester soil.mapped');
    await see('Soil permission SoilTester soil.mapped effective=true');
    await see('plugin=soil.mapped target=soilcheck.granted handler='+handler);
    if (quiet) {
        await freshReply('soilquietstop start','SoilQuietStop requires the server console.');
        say('soilquietstop start');
        await see('SoilQuietStop refused: players online.');
    }
    await send('soilplugins channels');
    await send('soilplugins nodes soil.');
    await send('soilplugins permission SoilTester soil.mapped');
    for (const msg of ['muted','paper-muted','no-viewers','permission','legacy','paper','keep']) {
        await sendLine('soil-chat-'+msg);
    }
    await see('WITNESS bukkit muted');
    await see('WITNESS paper saw muted');
    await see('WITNESS permission worker-to-owner grant=true');
    await until(()=>playerChat.some(p=>p.raw==='soil-chat-keep'),'chat delivery after cancelled messages');
    assert.deepEqual(playerChat.filter(p=>p.raw.startsWith('soil-chat-')).map(p=>[p.raw,p.display]),[
        ['soil-chat-legacy','Bukkit edited'],['soil-chat-paper','Paper edited'],['soil-chat-keep','soil-chat-keep']]);
    assert.ok(!chat.some(p=>p.text.includes('soil-chat-')));
    mark.push('Bukkit and Paper chat edits, cancellation and restricted viewers');
    if (mode==='bridge' && !paced) await checkChatViewers();
    await send('shellotest a b');
    await message('Hello SoilTester a|b online=1');
    await send('soilspigot');
    await message('WITNESS spigot SoilTester');
    await send('soiladmincheck');
    await send('soilhello blocked');
    await message('WITNESS command cancelled');
    await send('soilhello redirected');
    await message('Hello SoilTester rewritten online=1');
    assert.ok(!chat.slice(protectedFrom).some(p=>/WITNESS admin SoilTester|Hello SoilTester blocked/.test(p.text)));
    assert.ok(!chat.some(p=>/Soil channels=|Soil nodes=|Soil permission SoilTester|mod:soilcheck\/echo|UNRESOLVED plugin=/.test(p.text)));
    mark.push('admin diagnostics protected');
    mark.push('no permission or cancellation bypass');
    bot.write('tab_complete',{transactionId:27,text:'/soilhello p'});
    await until(()=>tabs.some(p=>p.transactionId===27),'tab completion');
    assert.deepEqual(tabs.find(p=>p.transactionId===27).matches.map(m=>m.match),['ping','pong']);
    await send('soilinterop');
    await see('WITNESS exports follow native and unresolved mappings');
    await see('WITNESS dynamic context and offline integer intact');
    await message((mode==='default'||mode==='forgeperms')?'plugin=false,false,true forge=false,true,true limit=37':
        mode==='external'?'plugin=true,false,true forge=true,true,true limit=37':
        'plugin=true,false,true forge=true,false,true limit=37');
    await send('soilinterop revoke');
    await message(mode==='external'?'plugin=true,true,false forge=true,true,false limit=37':
        'plugin=false,true,false forge=false,true,false limit=37');
    const editedPaper=slot=>'Inventory[{Slot:'+slot+'b,id:"minecraft:paper",Count:4b,tag:{soil_probe:100,CustomModelData:725,HideFlags:9s,Unbreakable:0b,Damage:0,display:{Lore:[]}}}]';
    if (nativeProbe) {
        if (returning) {
            await nativeStacks('SOIL_NATIVE_RESTORED');
            say('execute if data entity SoilTester '+editedPaper(29)+' run say SOIL_META_RESTORED');
            await until(()=>serverLog.includes('SOIL_META_RESTORED'),'restored item tag types',5000,false);
        }
        await checkTags();
    }
    if (!nativeProbe || returning) say('clear SoilTester');
    if (nativeProbe) {
        say('execute unless data entity SoilTester Inventory[0] run say SOIL_FIXTURE_EMPTY');
        await until(()=>serverLog.includes('SOIL_FIXTURE_EMPTY'),'expected an empty fixture inventory',5000,false);
    }
    let sequence=5;
    if (nativeProbe) {
        // The previous save was checked above. Exercise the empty inventory
        // before installing Forge stacks that cannot round-trip through Bukkit.
        guiProof=await exerciseGui({bot,say,send,until,chat,plain,log:()=>serverLog});
        menuCloseProof=await exerciseMenuClose({bot,say,send,until,chat,plain,log:()=>serverLog});
        reentryProof=await exerciseMenuReentry({bot,say,send,until,chat,plain,log:()=>serverLog});
        bot.write('held_item_slot',{slotId:0});
        blockCallbackProof=await exerciseBlockCallbacks({bot,say,until,positions,log:()=>serverLog});
        nativeChestProof=await exerciseNativeChest({bot,say,send,until,chat,positions,plain,
            nextSequence:()=>++sequence,log:()=>serverLog});
        hopperPickupProof=await exerciseHopperPickup({say,send,until,chat,positions,log:()=>serverLog});
        hopperMoveProof=await exerciseHopperMove({say,send,until,positions,log:()=>serverLog});
        bucketProof=await exerciseBucket({bot,say,send,chat,until,positions,nextSequence:()=>++sequence,log:()=>serverLog});
        entityUseProof=await exerciseEntityUse({bot,say,send,chat,until,positions,log:()=>serverLog});
        breakDropsProof=await exerciseBreakDrops({bot,say,chat,until,positions,nextSequence:()=>++sequence,log:()=>serverLog});
        pickupProof=await exercisePickup({say,chat,until,positions,testPlayer,log:()=>serverLog});
        forgePickupProof=await exerciseForgePickup({say,chat,until,positions,log:()=>serverLog});
        dropProof=await exerciseDrop({bot,say,chat,until,positions,nextSequence:()=>++sequence,log:()=>serverLog});
        swapProof=await exerciseSwap({bot,say,chat,until,positions,nextSequence:()=>++sequence,log:()=>serverLog});
        forgeHandsProof=await exerciseForgeHands({bot,say,send,chat,until,positions,nextSequence:()=>++sequence,log:()=>serverLog});
        heldProof=await exerciseHeld({bot,say,send,chat,until,log:()=>serverLog});
        heldForgeProof=await exerciseHeldForge({bot,say,send,chat,until,nextSequence:()=>++sequence,log:()=>serverLog});
        commandTreeProof=await exerciseCommandTree({bot,say,send,chat,until,log:()=>serverLog});
        dimensionCommandProof=await exerciseDimensionCommands({bot,say,send,chat,until,log:()=>serverLog});
        // Do not issue setblock on an existing chest. Minecraft can clear its
        // contents before deciding that the block state did not change.
        if (!returning) {
            say('setblock 3 82 3 soilcheck:probe_block');
            say('setblock 5 82 3 minecraft:chest[facing=north]{Items:[{Slot:5b,id:"soilcheck:gear",Count:9b,tag:{probe:51}}]}');
            say('setblock 9 82 3 minecraft:chest{Items:[{Slot:3b,id:"minecraft:brick",Count:2b}]}');
            say('setblock 13 82 3 minecraft:barrel[facing=up]'+sealedTag);
        }
        say('setblock 11 82 3 minecraft:chest{Items:[{Slot:3b,id:"minecraft:stone",Count:2b,tag:{soil_probe:811}}]}');
        say('execute if data block 5 82 3 Items[{Slot:5b,id:"soilcheck:gear",Count:9b,tag:{probe:51}}] if data block 9 82 3 Items[{Slot:3b,id:"minecraft:brick",Count:2b}] if data block 11 82 3 Items[{Slot:3b,id:"minecraft:stone",Count:2b,tag:{soil_probe:811}}] if '+sealedAt('13 82 3',returning?'east':'up')+' run say SOIL_NATIVE_READY');
        await see('SOIL_NATIVE_READY');
        say('item replace entity SoilTester hotbar.8 with soilcheck:gear{probe:42} 7');
    }
    // Editing the name and model must preserve explicit defaults, empty lore and the short tag type.
    say('item replace entity SoilTester hotbar.0 with minecraft:paper{soil_probe:100,HideFlags:9s,Unbreakable:0b,Damage:0,display:{Name:\'{"text":"SoilOriginal"}\',Lore:[]}} 3');
    say('execute if data entity SoilTester Inventory[{Slot:0b,Count:3b,tag:{soil_probe:100,HideFlags:9s,Unbreakable:0b,Damage:0,display:{Lore:[]}}}] run say SOIL_ITEM_SETUP');
    await see('SOIL_ITEM_SETUP');
    if (nativeProbe) {
        await freshReply('soilinterop native','WITNESS native inventory and block preserved');
        // Replacing the ordinary chest drops its stack onto the lower menu
        // fixture. Account for exactly this drop before it can survive a restart.
        say('execute store result storage soilcheck:proof ordinary int 1 run kill @e[type=item,nbt={Item:{id:"minecraft:stone",Count:2b,tag:{soil_probe:811}}}]');
        say('execute if data storage soilcheck:proof {ordinary:1} unless entity @e[type=item,nbt={Item:{tag:{soil_probe:811}}}] run say SOIL_ORDINARY_SETTLED');
        await until(()=>serverLog.includes('SOIL_ORDINARY_SETTLED'),'ordinary chest drop',10000,false);
        say('data remove storage soilcheck:proof ordinary');
        await nativeStacks('SOIL_NATIVE_SET');
    }
    await send('soilinterop items');
    await message('WITNESS inventory SoilEdited diamonds=2');
    // Later block checks replace the hotbar. Keep a copy in native slot 29 for the disk and restart checks.
    if (nativeProbe) say('item replace entity SoilTester inventory.20 from entity SoilTester hotbar.0');
    say('execute if data entity SoilTester '+editedPaper(0)+' run say SOIL_ITEM_OK');
    await see('SOIL_ITEM_OK');
    if (nativeProbe) await nativeStacks('SOIL_NATIVE_OK');
    say('gamemode creative SoilTester');
    say('fill 5 63 -2 10 63 3 minecraft:stone');
    if (nativeProbe) {
        say('fill 5 64 1 6 64 1 minecraft:stone');
        say('setblock 7 63 -2 soilcheck:probe_block');
        say('fill 5 64 -2 10 64 -1 minecraft:air');
        say('setblock 6 64 0 minecraft:air');
        say('setblock 9 64 0 minecraft:air');
    }
    say('setblock 7 64 1 minecraft:stone');
    say('setblock 8 64 1 minecraft:stone');
    const platformStart=positions.length;
    say('tp SoilTester 7.5 64 0.5');
    await until(()=>positions.slice(platformStart).some(p=>p.y===64&&p.x===7.5&&p.z===0.5),'plugin test platform');
    await delay(350);
    for(const x of nativeProbe?[5,6,7,8]:[7,8]) {
        bot.write('block_dig',{status:0,location:{x,y:64,z:1},face:2,sequence:nativeProbe?++sequence:x});
        if (nativeProbe) await see('WITNESS click left '+x);
        if (x>=7) await see(x===7?'WITNESS protected STONE':'WITNESS allowed 8');
        await delay(120);
    }
    await send('soilinterop state');
    await message('WITNESS block state minecraft:oak_stairs');
    say('execute if block 8 64 2 minecraft:oak_stairs[facing=west,half=top] run say SOIL_STATE_PROOF');
    await see('SOIL_STATE_PROOF');
    say('execute if block 7 64 1 minecraft:stone if block 8 64 1 minecraft:air run say SOIL_BLOCK_PROOF');
    await see('SOIL_BLOCK_PROOF');
    say('fill 6 64 -1 8 64 -1 minecraft:air');
    say('item replace entity SoilTester hotbar.0 with minecraft:glass 6');
    say('item replace entity SoilTester weapon.offhand with minecraft:glass 3');
    bot.write('held_item_slot',{slotId:0});
    await delay(350);
    sequence=Math.max(sequence,14);
    function useTop(x,z=-1,y=63,hand=0) {
        bot.write('block_place',{hand,location:{x,y,z},direction:1,cursorX:0.5,cursorY:1,cursorZ:0.5,
            insideBlock:false,sequence:++sequence});
    }
    for (const x of nativeProbe?[5,6,7,8,10]:[6,7,8]) {
        const hand=x===7?1:0,slot=hand?'OFF_HAND':'HAND';
        useTop(x,-1,63,hand);
        if (nativeProbe) {
            if (x===10) await see('SOIL_CLICK_FORGE_DENY');
            await see('WITNESS click right '+x+' '+slot);
        }
        if (x>=6 && x<=8) await see('WITNESS placement '+x+' '+slot,5000);
    }
    say('execute if block 6 64 -1 minecraft:air if block 7 64 -1 minecraft:air if block 8 64 -1 minecraft:glass run say SOIL_PLACE_PROOF');
    await see('SOIL_PLACE_PROOF',5000);
    if (nativeProbe) {
        useTop(7,-2);
        await see('SOIL_CLICK_MOD_DENY');
        useTop(6,0);
        await see('WITNESS click replaced target');
        useTop(9,0);
        await see('WITNESS click replaced item');
        say('execute if block 5 64 1 stone if block 6 64 1 stone if block 5 64 -1 air if block 10 64 -1 air '+
            'if block 7 64 -2 air if block 7 63 -2 soilcheck:probe_block if block 6 63 0 andesite if block 6 64 0 air '+
            'if block 9 64 0 air if data entity SoilTester Inventory[{Slot:0b,id:"minecraft:bricks",Count:3b}] run say SOIL_CLICK_PROOF');
        await see('SOIL_CLICK_PROOF');
        useTop(9,0);
        await see('WITNESS click replaced item used');
        say('item replace entity SoilTester hotbar.0 with minecraft:granite 3');
        say('execute if block 9 64 0 bricks if data entity SoilTester Inventory[{Slot:0b,id:"minecraft:granite",Count:3b}] run say SOIL_CLICK_READY');
        await see('SOIL_CLICK_READY');
        // GRANITE is a vanilla BlockItem with a test-only Forge capability.
        useTop(10);
        await see('WITNESS click native deny');
        useTop(9);
        await see('WITNESS click native allow');
        const end=Date.now()+8000;
        while (!serverLog.includes('SOIL_NATIVE_PLACE')) {
            assert.ok(!closed && Date.now()<end,'Native placement did not reach Forge');
            say('execute if block 9 64 -1 minecraft:granite run say SOIL_NATIVE_PLACE');
            await delay(250);
        }
        mark.push('SOIL_NATIVE_PLACE');
        blockChangeProof=await exerciseBlockChanges({bot,say,useTop,nextSequence:()=>++sequence,until,log:()=>serverLog});
        const opened=[],closedWindows=[];
        const onWindow=packet=>opened.push(packet.windowId);
        const onClose=packet=>closedWindows.push(packet.windowId);
        bot.on('open_window',onWindow);
        bot.on('close_window',onClose);
        const barrier=async marker=>{
            await see(marker);
            // /say uses profileless_chat in 1.20.1. A direct system message
            // is an unambiguous packet barrier for the receiving client.
            const token='window check '+marker;
            say('tellraw SoilTester '+JSON.stringify({text:token}));
            await until(()=>chat.some(p=>p.text===token&&!p.overlay),token,5000,false);
        };
        try {
            say('item replace entity SoilTester weapon.mainhand with minecraft:stick');
            say('setblock 9 64 2 minecraft:chest');
            say('setblock 10 64 2 minecraft:chest');
            say('gamemode spectator SoilTester');
            say('execute if entity @a[name=SoilTester,gamemode=spectator] if block 10 64 -1 air run say SOIL_CLICK_SPECTATOR');
            await barrier('SOIL_CLICK_SPECTATOR');
            useTop(9,2,64);
            await see('WITNESS click spectator deny');
            // Waiting for a chat packet from a later command also drains earlier window packets.
            say('say SOIL_CLICK_CLOSED');
            await barrier('SOIL_CLICK_CLOSED');
            clickWindows={denied:opened.length,opened,closed:closedWindows};
            assert.deepEqual(opened,[]);
            useTop(10,2,64);
            await see('WITNESS click spectator allow');
            await until(()=>opened.length>0,'one spectator chest opened');
            assert.deepEqual(closedWindows,[]);
            const closeStart=serverLog.length;
            await send('soilinterop close');
            await until(()=>serverLog.includes('WITNESS click spectator close'),'plugin closed chest',5000,false);
            const closing=serverLog.slice(closeStart);
            assert.equal(closing.split('WITNESS native chest close 27').length-1,1);
            assert.ok(closing.indexOf('WITNESS native chest close 27')<closing.indexOf('WITNESS click spectator close'));
            await until(()=>closedWindows.length>0,'one spectator chest closed',5000,false);
            assert.deepEqual(closedWindows,[opened[0]]);
            say('gamemode creative SoilTester');
            say('execute if entity @a[name=SoilTester,gamemode=creative] run say SOIL_CLICK_DONE');
            await barrier('SOIL_CLICK_DONE');
            assert.equal(opened.length,1);
            assert.deepEqual(closedWindows,opened);
        } finally {
            bot.removeListener('open_window',onWindow);
            bot.removeListener('close_window',onClose);
        }
        // Use the other close path too. The client closes a real double chest,
        // with distinct titles and sentinels at opposite ends of the menu.
        const doubles=[];
        const onDouble=packet=>doubles.push(packet.windowId);
        bot.on('open_window',onDouble);
        try {
            say('setblock 7 64 3 air');
            say('setblock 8 64 3 air');
            say('setblock 7 64 3 chest[facing=north,type=left]');
            say('setblock 8 64 3 chest[facing=north,type=right]');
            say('data merge block 7 64 3 {CustomName:\'"Left"\'}');
            say('data merge block 8 64 3 {CustomName:\'"Right"\'}');
            say('item replace block 8 64 3 container.0 with diamond 7');
            say('item replace block 7 64 3 container.26 with apple 3');
            say('gamemode spectator SoilTester');
            say('execute if block 7 64 3 chest[type=left] if block 8 64 3 chest[type=right] run say SOIL_DOUBLE_READY');
            await until(()=>serverLog.includes('SOIL_DOUBLE_READY'),'double chest formed',5000,false);
            useTop(7,3,64);
            await until(()=>doubles.length>0,'open native double chest',5000,false);
            assert.ok(doubles[0]>0 && doubles[0]!==opened[0]);
            bot.write('close_window',{windowId:doubles[0]});
            await until(()=>serverLog.includes('WITNESS native chest close 54'),'client closed double chest',5000,false);
            say('gamemode creative SoilTester');
            say('execute if entity @a[name=SoilTester,gamemode=creative] run say SOIL_DOUBLE_DONE');
            await until(()=>serverLog.includes('SOIL_DOUBLE_DONE'),'after client close',5000,false);
            assert.equal(doubles.length,1);
            assert.deepEqual([...serverLog.matchAll(/^INFO: WITNESS native chest close (\d+)\r?$/gm)].map(m=>Number(m[1])),[27,54]);
        } finally { bot.removeListener('open_window',onDouble); }
    }
    await send('soilinterop move');
    await see('WITNESS game mode cancelled',5000);
    await message('WITNESS teleport cancelled and redirected');
    say('execute as SoilTester at @s if entity @s[gamemode=creative,x=7.5,y=64,z=0.5,distance=..0.05] run say SOIL_TELEPORT_PROOF');
    await see('SOIL_TELEPORT_PROOF',5000);
    if (mode==='bridge' && !paced) {
        await send('soilhello terrain'+(returning?' saved':''));
        await see('WITNESS terrain calls returned',5000);
        await see('WITNESS stored terrain '+(returning?'restored':'marked'),45000);
        await see('WITNESS terrain owner redirect and shared chunk',45000);
        await see('WITNESS terrain event cancelled',45000);
        assert.ok(serverLog.indexOf('WITNESS terrain calls returned')<serverLog.indexOf('WITNESS terrain owner redirect'));
        say('execute as SoilTester at @s if entity @s[x=-703.5,y=64,z=0.5,distance=..0.05] run say SOIL_ASYNC_PROOF');
        await see('SOIL_ASYNC_PROOF',5000);
        // Check the native queue after handover, including requests whose public
        // futures have been cancelled. Never grant the test player operator rights.
        const deadline=Date.now()+12000;
        let stats;
        for (;;) {
            const offset=serverLog.length;
            say('soilplugins chunks');
            await until(()=>serverLog.slice(offset).includes('asyncChunks queued='),'native chunk accounting',5000,false);
            const line=serverLog.slice(offset).match(/asyncChunks queued=[^\r\n]+/)[0];
            stats=Object.fromEntries([...line.matchAll(/\b([A-Za-z]+)=(\d+)/g)].map(([,key,n])=>[key,Number(n)]));
            if (stats.retained===0) break;
            assert(Date.now()<deadline,'stuck native chunk tickets');
            await delay(250);
        }
        assert.ok(stats.queued>=5 && stats.shared>=1 && stats.completed+stats.absent===stats.queued);
        assert.equal(stats.checked,returning?2:1);
        assert.equal(stats.absent,1);
        assert.equal(stats.reading,0);
        assert.equal(stats.loading+stats.timedOut+stats.rejected+stats.failed+stats.releaseErrors,0);
        assert.equal(stats.released,stats.completed);
        asyncChunks=stats;
        mark.push('all temporary chunk tickets released');
        const returningAt=positions.length;
        say('tp SoilTester 7.5 64 0.5 0 0');
        await until(()=>positions.slice(returningAt).some(p=>p.flags===0 && p.y===64 && p.x===7.5 && p.z===0.5 &&
                p.yaw===0 && p.pitch===0),
            'terrain return arrival',5000,false);
        say('execute as SoilTester at @s if entity @s[x=7.5,y=64,z=0.5,distance=..0.05] run say SOIL_RETURN_PROOF');
        await see('SOIL_RETURN_PROOF',5000);
        moveProof=await exerciseMove({bot,say,send,until,positions,log:()=>serverLog});
    }
    if (mode==='regional') {
        await see('mod:soilregioncheck/sum');
        say('forceload add 512 0');
        await delay(800);
        say('setblock 0 82 0 minecraft:stone');
        say('setblock 512 82 0 minecraft:gold_block');
        say('execute if block 0 82 0 minecraft:stone if block 512 82 0 minecraft:gold_block run say SOIL_REGIONS_READY');
        await see('SOIL_REGIONS_READY');
        const proof='WITNESS region workers=2 overlap=true ownerTick=true sum=106250325000';
        for (let i=0;i<3;i++) {
            const from=chat.length;
            await freshReply('soilinterop parallel',proof);
            const lines=chat.slice(from).map(c=>c.text).filter(s=>s.startsWith('WITNESS region'));
            assert.deepEqual(lines,['WITNESS region request returned',proof]);
        }
        say('regionforge status');
        await see('clockPeak=2');
        await see('clockCommitted=6');
        menuPreview=await exerciseMenuPreview({bot,chat,send,say,until,plain,log:()=>serverLog});
        say('forceload remove 512 0');
    }
    if (mode==='common'||mode==='luckperms'||mode==='forgeperms') await common();
    if (mode==='forgeperms') await forgePermissions();
    if (phase==='group-store') await groupPermissions(false);
    if (mode==='extras'||mode==='worldedit') {
        say('op SoilTester');
        try {
            await delay(650);
            say('fill 9 64 1 9 64 2 minecraft:air');
            const start=chat.length;
            for (const cmd of ['worldedit version','/pos1 9,64,1','/pos2 9,64,2','/set glass']) {
                if (mode==='worldedit' && cmd==='/set glass')
                    slashCommandProof=await exerciseSlashCommand({say,send,chat,until,log:()=>serverLog});
                await send(cmd);
                await delay(350);
            }
            say('execute if block 9 64 1 minecraft:glass if block 9 64 2 minecraft:glass run say SOIL_WORLDEDIT_OK');
            if (mode==='extras') {
                await see('EssentialsX 2.20.1 adapter active');
                say('soilhello checkEssentials');
                await see('WITNESS Essentials running and alias expanded');
                for (const cmd of ['essentials:balance','essentials:ping','essentials:me SoilAction']) await send(cmd);
                await message('Balance: $');
                await message('Pong!');
                await message('SoilTester SoilAction');
            }
            await see('SOIL_WORLDEDIT_OK',6000);
            await send('/undo');
            await delay(500);
            say('execute if block 9 64 1 minecraft:air if block 9 64 2 minecraft:air run say SOIL_UNDO_OK');
            await see('SOIL_UNDO_OK');
            say('setblock 9 64 1 minecraft:chest[facing=west]{Items:[{Slot:0b,id:"minecraft:diamond",Count:7b}],CustomName:\'{"text":"SoilChest"}\'}');
            say('execute if data block 9 64 1 Items[{Slot:0b,id:"minecraft:diamond",Count:7b}] run say SOIL_CHEST_READY');
            await see('SOIL_CHEST_READY');
            await send('/pos2 9,64,1');
            await delay(350);
            await send('/set stone');
            await delay(600);
            say('execute if block 9 64 1 minecraft:stone unless entity @e[type=item,x=9,y=64,z=1,distance=..4] run say SOIL_CHEST_SET');
            await see('SOIL_CHEST_SET',6000);
            await send('/undo');
            await delay(600);
            say('execute if block 9 64 1 minecraft:chest[facing=west] if data block 9 64 1 {CustomName:\'{"text":"SoilChest"}\'} if data block 9 64 1 Items[{Slot:0b,id:"minecraft:diamond",Count:7b}] unless entity @e[type=item,x=9,y=64,z=1,distance=..4] run say SOIL_CHEST_UNDO');
            await see('SOIL_CHEST_UNDO',6000);
            if (mode==='worldedit') {
                // Include a normal neighbor so a skipped or failed command cannot pass.
                say('setblock 9 64 1 minecraft:chest[facing=north]{Items:[{Slot:4b,id:"soilcheck:gear",Count:8b,tag:{probe:45}}]}');
                say('setblock 9 64 3 minecraft:barrel[facing=up]'+sealedTag);
                const sealed=sealedAt('9 64 3','up');
                say('execute if data block 9 64 1 Items[{Slot:4b,id:"soilcheck:gear",Count:8b,tag:{probe:45}}] if block 9 64 2 minecraft:air if '+sealed+' run say SOIL_EDIT_MIXED_READY');
                await see('SOIL_EDIT_MIXED_READY');
                await send('/pos2 9,64,3');
                await delay(350);
                await send('/set glass');
                await delay(650);
                say('execute if block 9 64 2 minecraft:glass if block 9 64 1 minecraft:chest[facing=north] if data block 9 64 1 Items[{Slot:4b,id:"soilcheck:gear",Count:8b,tag:{probe:45}}] if '+sealed+' unless entity @e[type=item,x=9,y=64,z=3,distance=..2] run say SOIL_EDIT_MIXED_KEPT');
                await see('SOIL_EDIT_MIXED_KEPT',6000);
            } else {
                say('data remove block 9 64 1 Items');
                say('setblock 9 64 1 minecraft:air');
            }
        } finally { say('deop SoilTester'); }
    }
    leaving=true;
    bot.end('complete');
    await see('WITNESS quit SoilTester');
    if (nativeProbe) eventProof.final=await readEvents({say,until,log:()=>serverLog},false);
    async function quietCommand(action,expected) {
        const from=serverLog.length;
        say('soilquietstop '+action);
        await until(()=>serverLog.slice(from).includes('SoilQuietStop '+expected),expected);
    }
    const beginQuiet=()=>quietCommand('start','waiting for 60 ticks and 3 seconds.');
    if (quiet) {
        await beginQuiet();
        await quietCommand('start','already waiting.');
        await quietCommand('status','waiting.');
        await quietCommand('cancel','cancelled.');
        await quietCommand('status','idle.');
        await beginQuiet();
    }
    const refused=mc.createClient({host:'127.0.0.1',port,username:'SoilRefused',version:'1.20.1',auth:'offline',hideErrors:true});
    let denied=false,admitted=false,refusal='';
    refused.on('login',()=>{admitted=true});
    refused.on('error',e=>{refusal+=e.message});
    refused.on('disconnect',p=>{refusal+=JSON.stringify(p)});
    refused.on('kick_disconnect',p=>{refusal+=JSON.stringify(p)});
    refused.on('end',msg=>{refusal+=msg;denied=true});
    try {
        await until(()=>denied,'pre-login rejection',20000);
        assert.ok(!admitted && !serverLog.includes('WITNESS login SoilRefused'),refusal);
        assert.match(refusal,/Soil refused this login/);
    } finally { if (!denied) refused.end('cleanup'); }
    if (quiet) {
        await see('SoilQuietStop cancelled by login activity.');
        await quietCommand('status','idle.');
        const markSave=serverLog.length;
        say('save-all flush');
        await until(()=>serverLog.slice(markSave).includes('Saved the game'),'saved before stop');
        const before=performance.now();
        await beginQuiet();
        await see('SoilQuietStop quiet period complete, requesting normal shutdown.',30000);
        const elapsed=Math.floor(performance.now()-before);
        assert.ok(elapsed>=3000,'must not request early shutdown');
        await until(()=>closed,'normal shutdown completed',120000);
        assert.equal(serverLog.split('quiet period complete, requesting normal shutdown.').length-1,1);
        assert.ok(!serverLog.includes('did not accept the stop command'));
        assert.ok(!serverLog.includes('slow shutdown'));
        quietStop={elapsedMs:elapsed,playerRefused:true,occupiedRefused:true,manualCancel:true,
            loginCancel:true,dispatches:1};
    }
    if (paced) {
        // A released pacing task does not override another negotiation listener's refusal.
        await see('WITNESS pre-login SoilRefused');
        const from=serverLog.length;
        say('regionforge logins');
        const row=/\blogins rate=1 capacity=40 pending=0 peak=1 queued=2 released=\d+ departed=\d+ overflow=0 stopped=0 errors=0\b/;
        await until(()=>row.test(serverLog.slice(from)),'paced login queue drained');
        const line=row.exec(serverLog.slice(from))[0];
        pacing=Object.fromEntries([...line.matchAll(/([a-z]+)=(\d+)/g)].map(m=>[m[1],Number(m[2])]));
        assert.ok(pacing.released>=1);
        assert.equal(pacing.released+pacing.departed,2);
    }
    status=serverLog.split(/\r?\n/).filter(s=>s.includes('Soil plugins ')&&s.includes('enabled=')).at(-1);
    assert.ok(status?.includes('failed=0'),String(status));
}
// The two phases intentionally run in separate server JVMs. Grant only the
// disposable fixture command, never administrative access to the game.
async function groupPermissions(restoreGrant) {
    const group='soilcheckgroup';
    const node=mode==='forgeperms'?'soilplugins.bukkit.soil.secret':'soil.secret';
    const user='lp user SoilTester ';
    // On the Bukkit route deny by alias. The Forge route uses the real node.
    const native=mode==='forgeperms'?'soilcheck.granted':'soil.mapped';
    const mapped=allowed=>freshReply('soilinterop alias','mapped='+allowed+' direct='+allowed+' forge='+allowed);
    async function confirm(line,token) {
        const from=serverLog.length;
        say(line);
        await until(()=>serverLog.slice(from).includes(token),token);
    }
    async function check(value) {
        await confirm('soilplugins permission SoilTester soil.secret','Soil permission SoilTester soil.secret effective='+value);
    }
    async function show(stage,secret,granted) {
        if (!display) return;
        const label='SoilDisplay-'+stage+'=';
        const values='%soil_secret%|%soil_build%|%soil_native%|%soil_missing%|%soil_unlisted%';
        const expected=[secret,granted,granted,false,'%soil_unlisted%'].join('|');
        await confirm('papi parse SoilTester '+label+values,label+expected);
        displayChecks.push({stage,secret,granted});
    }
    if (!restoreGrant) {
        await check(false);
        await show('initial',false,true);
        await confirm('lp creategroup '+group,group+' was successfully created');
        await confirm('lp group '+group+' permission set '+node+' true','Set '+node+' to true');
        await confirm('lp group '+group+' permission set '+native+' false','Set '+native+' to false');
        await confirm(user+'parent add '+group,'now inherits permissions from '+group);
        await mapped(false);
        await check(true);
        await show(restoreGrant?'restart':'inherited',true,false);
        await freshReply('soiladmincheck','WITNESS admin SoilTester');
        await confirm(user+'permission set '+node+' false','Set '+node+' to false');
        await check(false);
        await show('denied',false,false);
        const before=chat.length;
        await send('soiladmincheck');
        await freshReply('soilhello override','Hello SoilTester override online=1');
        assert.ok(!chat.slice(before).some(c=>c.text.includes('WITNESS admin SoilTester')));
        await confirm(user+'permission unset '+node,'Unset '+node);
        await check(true);
        await show('unset',true,false);
        await mapped(false);
        mark.push('persistent group inheritance with direct deny and unset');
    } else {
        assert.ok(returning,'run the matching group-store phase first');
        await mapped(false);
        await check(true);
        await show(restoreGrant?'restart':'inherited',true,false);
        await freshReply('soiladmincheck','WITNESS admin SoilTester');
        await confirm(user+'parent remove '+group,'no longer inherits permissions from '+group);
        await check(false);
        await mapped(true);
        await show('removed',false,true);
        await confirm('lp deletegroup '+group,group+' was successfully deleted');
        mark.push('group grant survived restart and removal revoked it');
    }
}
async function forgePermissions() {
    say('lp info');
    await see('Running LuckPerms v5.4.102');
    async function change(node,value) {
        const pos=serverLog.length;
        const option=value===null?'unset '+node:'set '+node+' '+value;
        const expected=(value===null?'Unset ':'Set ')+node+(value===null?'':' to '+value);
        say('lp user SoilTester permission '+option);
        await until(()=>serverLog.slice(pos).includes(expected),expected);
    }
    const exported='soilplugins.bukkit.soilcheck.exported';
    const command='soilplugins.bukkit.soil.secret';
    try {
        await change('soilcheck.build',true);
        await freshReply('soilinterop','plugin=true,true,false forge=true,true,false limit=37');
        await change('soilcheck.granted',false);
        await freshReply('soilinterop alias','mapped=false direct=false forge=false');
        await change(exported,true);
        await freshReply('soilinterop','plugin=true,true,true forge=true,true,true limit=37');
        await change(command,true);
        await freshReply('soiladmincheck','WITNESS admin SoilTester');
        await change(command,false);
        const deniedFrom=chat.length;
        await send('soiladmincheck');
        await freshReply('soilhello afterdeny','Hello SoilTester afterdeny online=1');
        assert.ok(!chat.slice(deniedFrom).some(c=>c.text.includes('WITNESS admin SoilTester')));
        mark.push('Bukkit command denied by Forge permissions');
        await change(exported,false);
        await freshReply('soilinterop','plugin=true,true,false forge=true,true,false limit=37');
    } finally {
        for (const node of [command,exported,'soilcheck.granted','soilcheck.build']) await change(node,null);
    }
    await freshReply('soilinterop','plugin=false,true,false forge=false,true,false limit=37');
    await freshReply('soilinterop alias','mapped=true direct=true forge=true');
    mark.push('Forge permission defaults restored on both sides');
}
async function common() {
    say('papi version');
    say('vault-info');
    await see('PlaceholderAPI (2.11.6)');
    await see(mode==='luckperms'?'[Vault] Permission: LuckPerms':'[Vault] Permission: SuperPerms');
    say('papi parse SoilTester Player=%player_name%');
    await see('Player=SoilTester');
    await message(returning?'[+] SoilTester has joined the server':
        'Welcome to the server, we hope you enjoy your time here and have a good time');
    if (mode==='luckperms') {
        say('lp info');
        await see('Running LuckPerms v5.5.103');
        say('lp user SoilTester permission set soilcheck.build true');
        await see('soilcheck.build');
        await delay(1400);
        await send('soilinterop');
        await message('plugin=true,true,false forge=true,true,false limit=37');
        say('lp user SoilTester permission unset soilcheck.build');
        await delay(1400);
        const boundary=chat.length;
        await send('soilinterop');
        await until(()=>chat.slice(boundary).some(c=>c.text.includes('plugin=false,true,false forge=false,true,false limit=37')),
            'LuckPerms revoke propagated to both APIs');
        try {
            say('lp user SoilTester permission set soilcheck.granted false');
            await see('Set soilcheck.granted to false');
            await freshReply('soilinterop alias','mapped=false direct=false forge=false');
            say('lp user SoilTester permission set soil.mapped true');
            await see('Set soil.mapped to true');
            await freshReply('soilinterop alias','mapped=false direct=false forge=false');
            say('lp user SoilTester permission unset soilcheck.granted');
            await see('Unset soilcheck.granted');
            await freshReply('soilinterop alias','mapped=true direct=true forge=true');
            say('lp user SoilTester permission set soil.mapped false');
            await see('Set soil.mapped to false');
            await freshReply('soilinterop alias','mapped=false direct=false forge=false');
        } finally {
            say('lp user SoilTester permission unset soilcheck.granted');
            say('lp user SoilTester permission unset soil.mapped');
        }
        await see('Unset soil.mapped');
        await freshReply('soilinterop alias','mapped=true direct=true forge=true');
    }
}
let failure;
function cleanup(label,operation) {
    try { operation(); }
    catch(e) { errors.push(label+': '+e.message); }
}
try { await main(); }
catch(e) { failure=e; }
finally {
    leaving=true;
    if (bot && !connection) cleanup('client close',()=>bot.end('cleanup'));
    if (child && !closed) {
        cleanup('stop',()=>say('stop'));
        const kill=setTimeout(()=>{errors.push('shutdown timeout');cleanup('terminate',()=>child.kill())},90000);
        const force=setTimeout(()=>cleanup('force stop test JVM',()=>child.kill('SIGKILL')),110000);
        await exit;
        clearTimeout(kill);
        clearTimeout(force);
    }
    cleanup('log close',()=>fs.closeSync(logfd));
    for (const [name,contents] of [['server.properties',original],[config,oldConfig],[aliases,oldAliases],['ops.json',oldOps]])
        cleanup('restore '+name,()=>restore(name,contents));
    if (paced) cleanup('restore '+loginConfig,()=>{
        restore(loginConfig,previousLoginConfig);
        assert.deepEqual(fs.existsSync(file(loginConfig))?fs.readFileSync(file(loginConfig)):undefined,previousLoginConfig);
    });
}
const bad=serverLog.split(/\r?\n/).filter(line=>/Plugin async tasks still running after shutdown timeout|^SEVERE:|^Exception in thread|^Caused by:|\/(?:ERROR|FATAL)\]|^java\..*(Error|Exception):/.test(line));
if (!closed || !serverLog.includes('Soil plugin runtime closed') || !serverLog.includes('All dimensions are saved'))
    errors.push('missing clean shutdown');
if (display && !serverLog.includes('Soil placeholders unregistered')) errors.push('expansion still registered');
try { assert.deepEqual(inventory(),installed); } catch { errors.push('test JARs changed during run'); }
let nativeItems,editedContainers,savedPaper,savedPlayerSha256;
if (!/WITNESS disable/.test(serverLog)) errors.push('missing plugin disable witness');
// Keep the first failure and still write a receipt if a post-shutdown verifier fails.
try {
    if (!failure && mode==='regional' && closed && code===0) verifyMenuPreview(menuPreview,serverLog,chat);
    if (!failure && mode==='worldedit' && closed && code===0) {
        verifySlashCommand(slashCommandProof,serverLog,chat);
        editedContainers=verifyEditedContainers(openTestSave(dir,'world').read('','region',0,0));
        mark.push('saved WorldEdit gear, glass and unopened loot container');
    }
    if (!failure && nativeProbe && closed && code===0) assert.ok(asyncChunks,'missing bridge completion evidence');
    if (!failure && asyncChunks && closed && code===0) {
        const {read,inventorySlots}=openTestSave(dir,'world');
        if (nativeProbe) {
            verifySealedLoot(read('','region',0,0),13,82,3);
            const slots=inventorySlots(testPlayer,[6,7,8,29]);
            savedPaper=slots.pop();
            assert.deepEqual(savedPaper,{Slot:29,id:'minecraft:paper',Count:4,tag:{soil_probe:100,CustomModelData:725,
                HideFlags:9,Unbreakable:0,Damage:0,display:{Name:'{"text":"SoilEdited"}',Lore:[]}}});
            nativeItems=storedItems(slots);
            mark.push('saved native slots and capability');
            verifyRegistry({returning,mark,chat,nativeItems},serverLog);
            verifyInteractions({mark,clickWindows,chat},serverLog);
            verifyGui(guiProof,serverLog);
            verifyNativeChest(nativeChestProof,serverLog);
            verifyNativeViewers(nativeViewersProof,serverLog);
            verifyHopperPickup(hopperPickupProof,serverLog);
            verifyHopperMove(hopperMoveProof,serverLog);
            verifyBucket(bucketProof,serverLog);
            verifyEntityUse(entityUseProof,serverLog);
            verifyMove(moveProof,serverLog);
            verifyMenuClose(menuCloseProof,serverLog);
            verifySharedMenu(sharedMenuProof,serverLog);
            verifySleep(sleepProof,serverLog);
            verifyRespawn(respawnProof,serverLog);
            permissionSessionProof=[...serverLog.matchAll(/^\[\d\d:\d\d:\d\d\] \[Server thread\/INFO\] \[SoilCheck\/\]: (SOIL_PERMISSION_[^\r\n]+)\r?$/gm)].map(m=>m[1]);
            assert.deepEqual(permissionSessionProof,[
                'SOIL_PERMISSION_EARLY owner=true listed=true grant=true build=false',
                'SOIL_PERMISSION_KEEP owner=true exported=true build=true',
                'SOIL_PERMISSION_HANDOFF owner=true listenerOld=true oldExported=false oldBuild=false freshExported=true freshBuild=true',
                'SOIL_PERMISSION_RESPAWN owner=true replaced=true shared=true oldExported=false oldBuild=false freshExported=true freshBuild=true',
                'SOIL_PERMISSION_LEFT owner=true exported=false build=false offlineBuild=false offlineExported=false limit=37 allowed=true blocked=false',
                'SOIL_PERMISSION_EARLY owner=true listed=true grant=true build=false',
                'SOIL_PERMISSION_ACTORS owner=true defaultGrant=true defaultDeny=false aliasExported=false aliasBuild=false aliasGrant=false',
                'SOIL_PERMISSION_PROVIDER owner=true calls=1 allowed=false restored=true',
                'SOIL_PERMISSION_DRIFT owner=true granted=false restored=true defaultBuild=false',
                'SOIL_PERMISSION_CHECK owner=true replaced=true oldExported=false oldBuild=false freshExported=true freshBuild=true offlineBuild=true offlineExported=true offlineLimit=37'
            ]);
            cloneCommandProof=[...serverLog.matchAll(/\[SoilCheck\/\]: (SOIL_CLONE_COMMAND [^\r\n]+)\r?$/gm)].map(m=>m[1]);
            assert.deepEqual(cloneCommandProof,['SOIL_CLONE_COMMAND removed=true old=false replacement=false cancelled=true']);
            assert.deepEqual(sessionExitProof,['WITNESS session exit armed','SOIL_SESSION_EXIT_HIDDEN','WITNESS session exit replaced']);
            assert.deepEqual(sessionExitEvents(serverLog),sessionExitProof);
            assert.deepEqual(commandSourceProof,['SOIL_COMMAND_SOURCE_CAPTURED',
                'SOIL_COMMAND_SOURCE_VERIFIED old=false fresh=true result=0 cancelled=true rewritten=true']);
            assert.deepEqual(commandSourceEvents(serverLog),commandSourceProof);
            assert.ok(serverLog.indexOf(commandSourceProof[0])<serverLog.indexOf(sessionExitProof[0]) &&
                serverLog.indexOf(sessionExitProof[2])<serverLog.indexOf(commandSourceProof[1]));
            verifyMenuReentry(reentryProof,serverLog);
            verifyBlockCallbacks(blockCallbackProof,serverLog);
            verifyBreakDrops(breakDropsProof,serverLog);
            verifyPickup(pickupProof,serverLog);
            verifyForgePickup(forgePickupProof,serverLog);
            verifyDrop(dropProof,serverLog);
            verifySwap(swapProof,serverLog);
            verifyForgeHands(forgeHandsProof,serverLog);
            verifyHeld(heldProof,serverLog);
            verifyHeldForge(heldForgeProof,serverLog);
            verifyCommandTree(commandTreeProof,serverLog);
            verifyCommandRefresh(commandRefreshProof,serverLog);
            verifyCommandPermission(commandPermissionProof,serverLog);
            verifyDimensionCommands(dimensionCommandProof,serverLog);
            verifyExperience(experienceProof,serverLog);
            verifyEvents(eventProof,serverLog);
            verifyBlockChanges(blockChangeProof,serverLog);
            savedPlayerSha256=playerDigest();
        }
        const chunk=read('','region',40,40);
        assert.equal(chunk.Status,'minecraft:full');
        assert.equal(chunk.xPos,40);
        assert.equal(chunk.zPos,40);
        assert.ok(chunk.sections.find(s=>s.Y===4).block_states.palette.some(b=>b.Name==='minecraft:emerald_block'));
        assert.equal(read('','region',53,53),undefined,'no-generate lookup created a region entry');
        mark.push('stored FULL terrain, absent region entry unchanged');
    }
} catch (e) {
    if (failure) errors.push('post-shutdown verification: '+e.message);
    else failure=e;
}
const result={mode,phase,pacing,quietStop,asyncChunks,viewerTrace,nativeItems,editedContainers,savedPaper,loadedPlayerSha256,savedPlayerSha256,clickWindows,
    guiProof,nativeChestProof,nativeViewersProof,hopperPickupProof,hopperMoveProof,bucketProof,menuCloseProof,sharedMenuProof,
    reentryProof,blockChangeProof,blockCallbackProof,breakDropsProof,entityUseProof,moveProof,
    pickupProof,forgePickupProof,sleepProof,sessionExitProof,permissionSessionProof,commandSourceProof,respawnProof,dropProof,swapProof,forgeHandsProof,
    heldProof,heldForgeProof,commandTreeProof,commandRefreshProof,slashCommandProof,experienceProof,eventProof,menuPreview,
    commandPermissionProof,dimensionCommandProof,cloneCommandProof,...(display?{displayChecks}:{}),
    returning,code,checks:mark.length,mark,status,
    errors,bad,chat,playerChat,sha256:installed,nativeChestEvidence:failure?.nativeChestEvidence,
    entityUseEvidence:failure?.entityUseEvidence,moveEvidence:failure?.moveEvidence,
    reason:failure?.message??errors[0]??(code!==0?'server exit '+code:undefined)};
fs.writeFileSync(file(base+'.json'),JSON.stringify(result,null,2)+'\n');
if (failure) throw failure;
assert.equal(code,0);
assert.deepEqual(errors,[]);
assert.deepEqual(bad,[]);
assert.match(serverLog,/Soil plugin runtime closed/);
console.log('PASS dedicated Forge',mode,mark.length,'milestones, clean shutdown');

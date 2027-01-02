// Protocol acceptance tests for original public plugins. Each test owns its two
// starts and a throwaway account. No secrets, host names or player IDs in proofs.
import assert from 'node:assert/strict';
import {spawn} from 'node:child_process';
import {createHash,randomBytes} from 'node:crypto';
import fs from 'node:fs';
import net from 'node:net';
import path from 'node:path';
import {fileURLToPath} from 'node:url';
import {createRequire} from 'node:module';
import {setTimeout as delay} from 'node:timers/promises';
import {followTeleports} from '../../test/integration/teleport.mjs';
import {authDiagnostics} from './auth-diagnostics.mjs';
import {readEvents} from './event-proof.mjs';
import {observeCommands,observeAuthCommandCounts,assertBalanceCommands} from './command-visibility.mjs';
import {exerciseAuthOnly,verifyAuthOnly} from './authme-only.mjs';
import {authCommandProof,verifyAuthCommandProof} from './auth-command-proof.mjs';
import {observeExperience,exerciseExperience,verifyExperience} from './essentials-experience.mjs';
import {exerciseCmiGui,verifyCmiGui} from './cmilib-gui.mjs';
import {verifyDisposalGui} from './disposal-gui.mjs';
import {exerciseAfkPickup,verifyAfkPickup,withAfkPickupConfig} from './afk-pickup-proof.mjs';

import {loadTrials,profiles,guarded,withLibrary,withChat,inventory,receipt,nativePermissions,dualLogin,authConfig,authOnly,knownPlatform} from './common-profiles.mjs';

const moduleRoot=fileURLToPath(new URL('../',import.meta.url));
const read=p=>fs.readFileSync(path.join(moduleRoot,p),'utf8');
const digest=data=>createHash('sha256').update(data).digest('hex');
const alice='SoilAmber',bob='SoilBeck';
function plain(value) {
    if(typeof value==='string')return value;
    if(Array.isArray(value))return value.map(plain).join('');
    return value?(value.text||value.translate||'')+plain(value.with)+plain(value.extra):'';
}
async function freePort() {
    const listener=net.createServer();
    return new Promise((ok,fail)=>{
        listener.once('error',fail);
        listener.listen(0,'127.0.0.1',()=>{const port=listener.address().port;listener.close(()=>ok(port))});
    });
}
function compiled(mode) {
    const result={};
    for (const [dir,file] of [['../build','regionforge-1.20.1-0.5.9.jar'],['build','soil-plugins-1.20.1-0.1.5.jar'],
            ['build','soil-runtime-1.20.1-0.1.5.jar'],['build','soil-plugins-installer.jar']])
        result[file]=digest(fs.readFileSync(path.join(moduleRoot,dir,file)));
    if(mode.startsWith('cmilib')) {
        const probe='test-library-probe-'+mode+'.jar';
        result[probe]=digest(fs.readFileSync(path.join(moduleRoot,'build',probe)));
    }
    return result;
}
async function test(folder,requested,settleBeforeStop) {
    const load=loadTrials.includes(requested)?await import('./common-load.mjs'):null;
    const negative=requested==='authme-negative',mode=negative?'authme':load?'full-stack':requested;
    const mc=negative?null:createRequire(new URL('../../test/integration/package.json',import.meta.url))('minecraft-protocol');
    const root=fs.realpathSync(folder);
    const file=name=>path.join(root,name);
    const auth=guarded(mode),library=withLibrary(mode),forge=nativePermissions(mode),chat=withChat(mode);
    const pair=dualLogin(mode),transfers=!auth||pair;
    const build=compiled(mode),expected=inventory(mode,build);
    const run={mode:load?requested:mode,inventorySha256:receipt(expected),build,starts:[]};
    if(load)run.load=[];
    const secrets=new Map((load?load.crowdNames:[alice,bob]).map(name=>[name,randomBytes(12).toString('hex')]));
    const containsSecret=value=>[...secrets.values()].some(secret=>value.includes(secret));
    function regular(name) {
        const f=file(name),info=fs.lstatSync(f);
        assert.ok(info.isFile() && info.nlink===1 && fs.realpathSync(f)===f,name);
        return fs.readFileSync(f);
    }
    function inspect() {
        const jars={};
        for (const dir of ['mods','plugins','soil-libs',...(auth?['soil-libs/authme']:[])]) {
            assert.ok(fs.lstatSync(file(dir)).isDirectory() && fs.realpathSync(file(dir))===file(dir));
            for (const entry of fs.readdirSync(file(dir)).filter(n=>/[.]jar$/i.test(n)))
                jars[dir+'/'+entry]=digest(regular(dir+'/'+entry));
        }
        assert.deepEqual(jars,expected);
    }
    assert.equal(regular('.regionforge-test-only').toString().trim(),'Disposable test server.');
    assert.match(regular('eula.txt').toString(),/^eula=true\s*$/m);
    const original=regular('server.properties');
    for(const key of ['server-ip=127.0.0.1','online-mode=true','level-name=world'])
        assert.ok(original.toString().split(/\r?\n/).includes(key));
    for(const name of ['test-results','world','ops.json','logs','usercache.json','plugins/Essentials',
            'plugins/LuckPerms','plugins/PlaceholderAPI','plugins/AuthMe/authme.db'])
        assert.ok(!fs.lstatSync(file(name),{throwIfNoEntry:false}),'Fresh fixture required: '+name);
    if(library) {
        assert.ok(fs.lstatSync(file('plugins/CMILib')).isDirectory());
        assert.deepEqual(fs.readdirSync(file('plugins/CMILib')),['config.yml']);
        assert.equal(regular('plugins/CMILib/config.yml').toString(),'Language: EN\nLanguageDownload: false\nAutoUpdate: false\n');
    }
    if(auth) assert.ok(regular('plugins/AuthMe/config.yml').toString()===authConfig(mode),'Unexpected AuthMe fixture configuration');
    inspect();
    fs.mkdirSync(file('test-results'));
    if(negative) {
        const {authFailures}=await import('./auth-failures.mjs');
        return authFailures({root,original,inspect,regular,read,run});
    }
    const isolatedAuth=authOnly(mode);
    const newAuthSetup=Boolean(load)||isolatedAuth||mode==='authme'||mode==='authme-legacy';
    if(newAuthSetup) {
        // Match the public launcher's first-install setting. Keep the other
        // combinations as controls with the original AuthMe cache enabled.
        fs.appendFileSync(file('plugins/AuthMe/config.yml'),'DataSource:\n    caching: false\n');
    }
    if(load) {
        // Only in a fresh, loopback-only test copy. All accounts originate from one address.
        fs.appendFileSync(file('plugins/AuthMe/config.yml'),'settings:\n    restrictions:\n        maxRegPerIp: '+load.population+'\n');
    }
    if(forge) {
        fs.mkdirSync(file('world/serverconfig'),{recursive:true});
        fs.writeFileSync(file('world/serverconfig/forge-server.toml'),'[server]\npermissionHandler = "luckperms:permission_handler"\n',{flag:'wx'});
    }
    let afkPickup;
    async function server(restart) {
        inspect();
        const port=await freePort();
        const properties=read('../test/integration/server.properties')
            .replace('max-players=4','max-players='+(load?load.population:4))
            .replace('server-port=0','server-port='+port).replace('online-mode=true','online-mode=false')
            .replace('enforce-secure-profile=true','enforce-secure-profile=false');
        for (const key of ['server-ip=127.0.0.1','server-port='+port,'online-mode=false','enable-rcon=false',
                'enable-query=false','level-name=world']) assert.ok(properties.split(/\r?\n/).includes(key));
        let child,exit,output='',closed=false,code=-1;
        const errors=[],clients=new Set(),checks=[],authSelections=[],commandVisibility=[];
        let cmiGui,disposalGui,experienceProof,authOnlyProof;
        const authTrees=!load && (mode==='authme' || mode==='authme-legacy') ? authCommandProof(restart,wait) : null;
        const diagnostic=auth&&!load?authDiagnostics(file('test-results/auth-failure.json'),restart):null;
        const check=label=>{assert.ok(!checks.includes(label));checks.push(label)};
        const safe=s=>[...secrets.values()].reduce((v,secret)=>v.replaceAll(secret,'[private]'),s).replaceAll(/§./g,'');
        async function wait(fn,label,ms=10000) {
            const until=Date.now()+ms;
            while (!fn()) {
                if(closed || errors.length || Date.now()>until) throw Error('Failed '+label+' '+errors.join(', '));
                await delay(35);
            }
        }
        function say(line) {assert.ok(!closed);child.stdin.write(line+'\n')}
        async function consoleReply(command,match) {
            const start=output.length;
            say(command);
            await wait(()=>output.includes(match,start),match);
        }
        // A separate diagnostic control. Do not mask failed direct shutdowns
        // or change the default profile receipts used by common-report.mjs.
        async function settle() {
            async function tick() {
                const from=output.length;
                say('time query gametime');
                let match;
                // A stdout chunk can end in the middle of the tick number.
                await wait(()=>match=/\bThe time is (\d+)\r?\n/.exec(output.slice(from)),'server game time');
                const value=Number(match[1]);
                assert.ok(Number.isSafeInteger(value),'invalid server game time');
                return value;
            }
            const first=await tick(),start=performance.now();
            let ticks;
            do {
                await delay(250);
                ticks=(await tick())-first;
                assert.ok(performance.now()-start<45000,'timed out waiting for idle server ticks');
            } while(ticks<60 || performance.now()-start<3000);
            const elapsedMs=Math.floor(performance.now()-start);
            await consoleReply('list','There are 0 of a max of');
            await consoleReply('soilplugins channels','pending=0/1024 deferred=0/64 bytes=0/4194304');
            return {ticks,elapsedMs,players:0,pending:0,deferred:0,bytes:0};
        }
        async function connect(name,flow='join') {
            const c={name,text:[],received:[],chat:[],rendered:[],overlays:[],positions:[],slots:[],selected:[],
                keeps:0,chunks:0,done:false,leaving:false};
            diagnostic?.begin(flow,name===alice?1:2,c);
            const bot=mc.createClient({host:'127.0.0.1',port,version:'1.20.1',username:name,auth:'offline',hideErrors:true});
            c.bot=bot;
            authTrees?.observe(bot);
            if (isolatedAuth) c.authCommands=observeAuthCommandCounts(bot);
            if (mode==='essentials') c.experience=observeExperience(bot);
            if (mode==='essentials' || mode==='essentials-play') c.commands=observeCommands(bot);
            bot.on('keep_alive',()=>c.keeps++);
            bot.on('map_chunk',()=>c.chunks++);
            function inventorySlot(item) {
                if (!item || typeof item.present!=='boolean') errors.push('missing item packet data');
                else c.slots.push(item.present?[item.itemId,item.itemCount]:null);
            }
            bot.on('window_items',p=>{if(p.windowId===0)inventorySlot(p.items[36])});
            bot.on('set_slot',p=>{if(p.windowId===0 && p.slot===36)inventorySlot(p.item)});
            bot.on('held_item_slot',p=>c.selected.push(p.slot));
            clients.add(c);
            bot.on('error',()=>{if(!c.leaving)errors.push('protocol error '+name)});
            bot.on('end',()=>{c.done=true;if(!c.leaving)errors.push('disconnected '+name)});
            bot.on('system_chat',p=>{
                let line;
                try {line=plain(JSON.parse(p.content))} catch {line=String(p.content)}
                if(containsSecret(line))errors.push('private test input echoed');
                if(p.isActionBar) c.overlays.push(safe(line));
                c.received.push(performance.now());
                c.text.push(safe(line));
            });
            bot.on('player_chat',p=>{
                c.chat.push(p.plainMessage);
                c.rendered.push({body:p.plainMessage,content:p.unsignedChatContent,name:p.networkName});
            });
            followTeleports(bot,p=>c.positions.push(p));
            await wait(()=>c.positions.length>0,'connected '+name,30000);
            // Let EssentialsSpawn finish its delayed first-join teleport.
            await delay(3000);
            return c;
        }
        async function disconnect(c) {
            const before=output.length;
            c.leaving=true;
            c.bot.end('complete');
            await wait(()=>c.done && output.includes(c.name+' left the game',before),'quit '+c.name);
            clients.delete(c);
        }
        async function reply(c,command,pattern,label) {
            const start=c.text.length;
            c.bot.chat('/'+command);
            try {await wait(()=>c.text.slice(start).some(line=>pattern.test(line)),label)}
            catch (e) {
                if(!auth)console.error('Last replies',c.text.slice(-5).map(s=>s.slice(0,140)));
                throw e;
            }
            // Non-OP clients share vanilla command and chat rate limits.
            await delay(940);
        }
        async function grant(c,node,allow=true) {
            const key=(forge?'soilplugins.bukkit.':'')+'essentials.'+node;
            await consoleReply('lp user '+c.name+' permission set '+key+' '+allow,'Set '+key+' to '+allow);
            if(forge && node==='balance') {
                await consoleReply('soilplugins permission '+c.name+' essentials.balance',
                    'essentials.balance effective='+allow+' explicit=UNSET forge='+(allow?'ALLOW':'DENY'));
            }
        }
        async function position(c,x,z) {
            await consoleReply('data get entity '+c.name+' Pos',c.name+' has the following entity data: ['+x+'d, -60.0d, '+z+'d]');
        }
        async function place(c,x,z) {
            const count=c.positions.length;
            await consoleReply('tp '+c.name+' '+x+' -60 '+z,'Teleported '+c.name+' to ');
            await wait(()=>c.positions.length>count,'teleport confirmation');
            await delay(260);
            await position(c,x,z);
        }
        async function balance(c,n) {
            await reply(c,'balance',new RegExp('^Balance: \\$'+n+'(?:\\.00)?$'),'balance '+n);
        }
        async function restrictions(c,stage) {
            await authTrees?.locked(stage);
            diagnostic.step('locked-inventory');
            if (stage!=='logout') assert.ok(c.slots.length>0 && c.slots.every(v=>v===null),'initial hotbar masked');
            assert.equal(c.slots.at(-1),null,'hidden hotbar');
            const cursor=c.slots.length;
            diagnostic.step('locked-commands');
            await reply(c,'list',/must be authenticated/i,'deny vanilla');
            await reply(c,'essentials:balance',/must be authenticated/i,'deny namespaced command');
            diagnostic.step('locked-position');
            await place(c,3.5,3.5);
            diagnostic.step('locked-movement');
            const start=c.positions.length;
            c.bot.write('position',{x:4.5,y:-60,z:3.5,onGround:true});
            await wait(()=>c.positions.length>start,'movement corrected');
            await position(c,3.5,3.5);
            diagnostic.step('locked-item');
            await consoleReply('item replace entity '+c.name+' hotbar.0 with minecraft:glass 4','Replaced a slot on '+c.name);
            c.selectionStart=c.selected.length;
            c.bot.write('held_item_slot',{slotId:4});
            await delay(130);
            const put=()=>c.bot.write('block_place',{hand:0,location:{x:3,y:-61,z:5},direction:1,
                cursorX:0.5,cursorY:1,cursorZ:0.5,insideBlock:false,sequence:17});
            put();
            await delay(320);
            await consoleReply('execute if block 3 -60 5 minecraft:air run say SoilPlaceBlocked','SoilPlaceBlocked');
            await consoleReply('data get entity '+c.name+' SelectedItemSlot','following entity data: 0');
            await consoleReply('data get entity '+c.name+' SelectedItem.Count','following entity data: 4b');
            assert.equal(c.slots.at(-1),null,'hidden held item');
            assert.ok(c.slots.slice(cursor).every(v=>v===null),'locked inventory remains hidden');
            diagnostic.step('locked-chat');
            const denied=c.text.length;
            c.bot.chat('SoilPrivateText');
            await wait(()=>c.text.slice(denied).some(l=>/authenticated|log in|login|chat/i.test(l)),'deny chat');
            assert.equal(c.chat.includes('SoilPrivateText'),false);
            check(stage+'-commands-motion-item-chat-masked');
        }
        async function unlock(c,first) {
            async function selectionCount(expected) {
                const rows=await readEvents({say,until:wait,log:()=>output},false);
                const held=rows.find(row=>row.event==='PlayerItemHeldEvent');
                assert.ok(held.registered>0,'missing selection listener in authentication profile');
                assert.deepEqual([held.dispatched,held.cancelled,held.failed],[expected,0,0]);
                return held.dispatched;
            }
            const before=await selectionCount(authSelections.length*2);
            diagnostic.step(first?'register':'login');
            const secret=secrets.get(c.name);
            assert.ok(secret);
            const alias=pair && c.name===bob;
            const label=first?(alias?'reg':'register'):(alias?'l':'login');
            authTrees?.beforeUnlock(first);
            await reply(c,label+' '+secret+(first?' '+secret:''),/Successful login!/i,'authentication complete');
            if(first) {
                diagnostic.step('registration-notice');
                assert.ok(c.text.some(t=>/Successfully registered/i.test(t)));
            }
            diagnostic.step('unlocked-command');
            await authTrees?.unlocked();
            await reply(c,'list',/^commands\.list\.players/i,'vanilla allowed');
            // Minecraft 1.20.1 glass in hotbar slot zero. The native stack never left the server.
            diagnostic.step('restore-inventory');
            await wait(()=>c.slots.at(-1)?.[0]===166 && c.slots.at(-1)[1]===4,'held stack restored');
            const corrections=c.selected.slice(c.selectionStart);
            assert.equal(corrections.at(-1),0,'locked selection was not reconciled on authentication');
            // Query the authoritative slot after each real change. Console and
            // play packets can enter the server thread on different ticks.
            for (const slotId of [4,0]) {
                const start=output.length;
                c.bot.write('held_item_slot',{slotId});
                let next=0;
                await wait(()=>{
                    if (output.slice(start).replaceAll('\r\n','\n').includes(
                            c.name+' has the following entity data: '+slotId+'\n')) return true;
                    if (Date.now()>=next) {say('data get entity '+c.name+' SelectedItemSlot');next=Date.now()+150;}
                    return false;
                },'authenticated selection '+slotId);
            }
            const after=await selectionCount(before+2);
            authSelections.push({locked:0,corrected:corrections.at(-1),unlocked:[4,0],before,after});
        }
        async function ordinary(c) {
            await place(c,3.5,3.5);
            c.bot.write('position',{x:4.5,y:-60,z:3.5,onGround:true});
            await delay(400);
            await position(c,4.5,3.5);
            c.bot.write('block_place',{hand:0,location:{x:3,y:-61,z:5},direction:1,
                cursorX:0.5,cursorY:1,cursorZ:0.5,insideBlock:false,sequence:22});
            await delay(350);
            await consoleReply('execute if block 3 -60 5 minecraft:glass run say SoilPlaceAllowed','SoilPlaceAllowed');
            await consoleReply('data get entity '+c.name+' SelectedItem.Count','following entity data: 3b');
            assert.deepEqual(c.slots.at(-1),[166,3]);
            await consoleReply('setblock 3 -60 5 air','Changed the block');
            c.bot.chat('SoilAllowedText');
            await wait(()=>c.chat.includes('SoilAllowedText'),'allow chat');
            check('allowed-motion-item-chat');
        }
        async function teleport(c,command,pattern,x,z) {
            const start=c.positions.length;
            await reply(c,command,pattern,command);
            await wait(()=>c.positions.length>start,'arrived '+command);
            await position(c,x,z);
        }
        async function exerciseLibrary(c) {
            const version=mode==='cmilib-1596'?'1.5.9.6':'1.6.1.6';
            assert.ok(output.includes('CMILib '+version+' adapter active'));
            assert.ok(output.includes('Successfully registered internal expansion: cmil ['+version+']'));
            await consoleReply('cmil help','/cmil clearcache - Clear cache');
            await wait(()=>output.includes('/cmil reload - Reloads plugins config and locale files'),'CMILib help');
            check('library-enabled-help-expansion');
            await reply(c,'cmil clearcache',/don.t have permission/i,'ordinary player denied');
            await consoleReply('cmil reload','CMIL Configs and locale files reloaded!');
            check('library-deny-and-console-reload');
            if(mode.startsWith('cmilib')) {
                for(const part of ['player','resolve','tags','texture','overlay'])
                    await reply(c,'soilcmiprobe '+part,new RegExp('^SoilLibraryOK '+part+'$'),'CMILib API '+part);
                await wait(()=>c.overlays.includes('SoilLibraryOverlay'),'action bar packet');
                check('external-consumer-player-item-nbt-head-overlay');
                cmiGui=await exerciseCmiGui({c,version,reply,wait,say,plain,output:()=>output});
            }
        }
        async function exerciseChat(c,observers) {
            if(!restart) {
                await grant(c,'chat.color');
                await grant(c,'nick');
            }
            if(restart && mode==='essentials-chat') {
                await consoleReply('team add SoilChat','Created team');
                say('team modify SoilChat prefix {"text":"[TeamTest] "}');
                say('team join SoilChat '+c.name);
            }
            await reply(c,'nick SoilAlias',/nickname is now .*SoilAlias/i,'nickname');
            const body='&aSoilGreen'+(restart?'B':'A');
            c.bot.chat(body);
            for(const viewer of observers) {
                const matches=()=>viewer.rendered.filter(m=>m.body===body);
                await wait(()=>matches().length>0,'chat packet for '+viewer.name);
                await delay(200);
                assert.equal(matches().length,1,'one native chat delivery');
                const packet=matches()[0],content=JSON.parse(packet.content);
                const rendered=plain(content);
                assert.ok(rendered.includes('~SoilAlias')||plain(JSON.parse(packet.name)).includes('~SoilAlias'));
                assert.ok(rendered.endsWith(body.slice(2)));
                if(restart && mode==='essentials-chat') assert.ok(rendered.includes('[TeamTest]'),'live scoreboard prefix');
                assert.match(packet.content,/"color":"green"/);
                assert.ok(!viewer.text.some(s=>s.includes(body.slice(2))),'no system-chat duplicate');
            }
            await reply(c,'nick off',/nickname is now .*SoilAmber|no longer have a nickname|nickname removed/i,'nickname cleared');
            if(restart && mode==='essentials-chat') {
                await consoleReply('team remove SoilChat','Removed team');
                check('native-team-prefix');
            }
            check('nickname-colored-native-chat-'+observers.length);
        }
        async function essentials(c) {
            if (!restart) {
                await reply(c,'balance',/do not have access/i,'non-op default');
                check('default-deny');
                for (const node of ['ping','balance','home','sethome','spawn','warp','setwarp','fly','back','pay','whois','heal','feed','msg','tpa'])
                    await grant(c,node);
                await reply(c,'essentials:ping',/^Pong!/,'ping');
                await balance(c,0);
                await consoleReply('eco give '+c.name+' 75','New balance: $75');
                await balance(c,75);
                check('grant-and-credit');
                await place(c,9.5,11.5);
                await reply(c,'sethome',/^Home set to current location/,'sethome');
                await place(c,-3.5,-3.5);
                await reply(c,'setwarp SoilPoint',/Warp SoilPoint set/i,'setwarp');
                check('saved-home-and-warp');
            }
            await balance(c,transfers&&restart?55:75);
            await place(c,4.5,7.5);
            await teleport(c,'home',/Teleporting to home/i,9.5,11.5);
            await teleport(c,'warp SoilPoint',/Warping to SoilPoint/i,-3.5,-3.5);
            await teleport(c,'spawn',/Teleporting/i,0.5,0.5);
            check('home-warp-spawn-coordinates');
            await reply(c,'fly',/fly mode enabled/i,'enable flight');
            await consoleReply('data get entity '+c.name+' abilities.mayfly','following entity data: 1b');
            await reply(c,'fly',/fly mode disabled/i,'disable flight');
            await consoleReply('data get entity '+c.name+' abilities.mayfly','following entity data: 0b');
            check('flight-on-off');
            await consoleReply('effect give '+c.name+' minecraft:slowness 60 0 true','Applied effect Slowness to '+c.name);
            await consoleReply('damage '+c.name+' 6 minecraft:generic','Applied 6.0 damage to '+c.name);
            await reply(c,'heal',/You have been healed/i,'heal');
            await consoleReply('data get entity '+c.name+' Health','following entity data: 20.0f');
            await consoleReply('effect clear '+c.name+' minecraft:slowness',"Target doesn't have the requested effect");
            if(!restart) {
                await reply(c,'feed',/Time before next heal/i,'shared cooldown');
                await grant(c,'heal.cooldown.bypass');
                check('shared-cooldown-and-permission');
            }
            await reply(c,'feed',/appetite was sated/i,'feed');
            await reply(c,'whois '+c.name,/Health: 20\/20/,'whois');
            check('heal-clears-slowness-feed-whois');
            const visibility=mode==='essentials'?c.commands:null;
            if (visibility) commandVisibility.push(await assertBalanceCommands(visibility,wait,'baseline'));
            const beforeRevoke=visibility?.count;
            await grant(c,'balance',false);
            await reply(c,'balance',/do not have access/i,'explicit deny');
            if (visibility) commandVisibility.push(await assertBalanceCommands(visibility,wait,'revoked',beforeRevoke));
            const beforeGrant=visibility?.count;
            await grant(c,'balance');
            await balance(c,transfers&&restart?55:75);
            if (visibility) commandVisibility.push(await assertBalanceCommands(visibility,wait,'restored',beforeGrant));
            check('revoke-regrant');
            if (transfers) {
                const receiver=await connect(bob);
                if(pair) {
                    await restrictions(receiver,'second');
                    diagnostic.step('locked-isolation');
                    await balance(c,restart?55:75);
                    assert.ok(!c.chat.includes('SoilPrivateText'),'locked sender cannot reach authenticated player');
                    await unlock(receiver,!restart);
                    check(restart?'saved-login-alias':'register-alias');
                    diagnostic.step('session-isolation');
                    await reply(receiver,'fly',/do not have access/i,'no inherited flight permission');
                    await consoleReply('data get entity '+receiver.name+' abilities.mayfly','following entity data: 0b');
                    check('independent-authenticated-sessions');
                    diagnostic.finish();
                }
                if(!restart) {
                    for(const node of ['balance','tpaccept','msg']) await grant(receiver,node);
                    await balance(receiver,0);
                    await reply(c,'pay '+bob+' 20',/20.*sent|sent.*20|paid.*20/i,'transfer');
                }
                await balance(c,55);
                await balance(receiver,20);
                if(chat) await exerciseChat(c,[c,receiver]);
                const before=receiver.text.length;
                await reply(c,'essentials:msg '+bob+' SoilDirectText',/SoilDirectText/,'message sent');
                await wait(()=>receiver.text.slice(before).some(l=>l.includes('SoilDirectText')&&l.includes(c.name)),'message received');
                await place(c,8.5,9.5);
                await place(receiver,-6.5,-7.5);
                const request=receiver.text.length,teleports=c.positions.length;
                await reply(c,'tpa '+bob,/request.*sent/i,'teleport request');
                await wait(()=>receiver.text.slice(request).some(l=>l.includes(c.name)&&/teleport/i.test(l)),'request received');
                await reply(receiver,'tpaccept',/request.*accepted/i,'accept request');
                await wait(()=>c.positions.length>teleports,'teleport to second player');
                await position(c,-6.5,-7.5);
                await teleport(c,'back',/Returning|previous location|teleporting/i,8.5,9.5);
                check('direct-message-tpa-accept-back');
                await disconnect(receiver);
                check(restart?'payment-preserved':'payment-both-balances');
            } else if(chat) await exerciseChat(c,[c]);
        }
        try {
            fs.writeFileSync(file('server.properties'),properties);
            const win=process.platform==='win32';
            const java=process.env.JAVA_HOME?path.join(process.env.JAVA_HOME,'bin',win?'java.exe':'java'):'java';
            child=spawn(java,['-Xms512m','-Xmx1850m','-XX:ActiveProcessorCount=4','-Duser.language=en',
                '-Dfile.encoding=UTF-8','-Dforge.disableUpdateChecker=true','-Dluckperms.auto-install-translations=false',
                '@libraries/net/minecraftforge/forge/1.20.1-47.4.32/'+(win?'win':'unix')+'_args.txt','nogui'],
                {cwd:root,windowsHide:true,stdio:['pipe','pipe','pipe']});
            exit=new Promise(resolve=>child.once('close',n=>{closed=true;code=n;resolve()}));
            child.once('error',()=>errors.push('java spawn failed'));
            child.stdin.on('error',()=>errors.push('stdin failed'));
            for(const stream of [child.stdout,child.stderr]) {
                stream.setEncoding('utf8');
                stream.on('data',text=>{output+=text});
            }
            const count=Object.keys(expected).filter(n=>n.startsWith('plugins/')).length;
            await wait(()=>output.includes('Done (') && output.includes('Soil plugins 0.1.5 | enabled='+count+' failed=0'),
                'plugin startup',135000);
            check('all-enabled');
            if(mode==='full-utility') {
                // Forge reports its compatibility decisions after the plugin ready line.
                await wait(()=>output.includes('[RegionForge] Dimension guard: '),'Forge dimension policy');
                assert.ok(output.includes('[RegionForge] compatProfile=strict '),'strict mod rules');
                const guard=output.match(/\[RegionForge\] Dimension guard: \d+ unreviewed mod\(s\): ([^\r\n]+)/);
                assert.ok(guard,'unreviewed mods must keep the dimension guard');
                for(const id of ['clumps','ferritecore','jade','modernfix','soilplugins'])
                    assert.ok(guard[1].split(', ').includes(id),id);
                check('four-mod-strict-dimension-guard');
            }
            if (!mode.startsWith('cmilib')) {
                if (isolatedAuth) {
                    assert.equal(count,1,'only the pinned AuthMe plugin may be loaded');
                } else if(forge) {
                    assert.ok(output.includes('Active Forge permission handler luckperms:permission_handler'));
                    assert.ok(output.includes('Using superperms-based permissions.'));
                } else {
                    assert.ok(output.includes('Using Vault based permissions (LuckPerms)'));
                    assert.ok(output.includes('Resolved configuration value from system property: luckperms.auto-install-translations = false'));
                }
                if(chat) assert.ok(output.includes('Enabled EssentialsChat v2.21.2'));
                if (!isolatedAuth) await wait(()=>output.includes('Essentials found a compatible payment resolution method: Vault Compatibility Layer'),'Vault economy hook');
                if(auth) {
                    assert.ok(output.includes('SQLite Setup finished'));
                    assert.equal(output.includes('Hooked successfully into Essentials'),!isolatedAuth);
                    const prepared=output.indexOf('AuthMe registration services ready');
                    assert.ok(prepared>=0 && prepared<output.indexOf('Soil plugins 0.1.5 | enabled='),'registration before admission');
                    check('registration-services-ready');
                    if(newAuthSetup) {
                        const lines=regular('plugins/AuthMe/config.yml').toString().split(/\r?\n/);
                        const start=lines.indexOf('DataSource:');
                        assert.ok(start>=0&&lines.lastIndexOf('DataSource:')===start);
                        const fields=[];
                        for(const line of lines.slice(start+1)) {
                            if(/^[^\s#]/.test(line))break;
                            if(/^    (?:backend|caching):/.test(line))fields.push(line.trim());
                        }
                        // Never include account data or general config contents in a failure.
                        assert.ok(fields.length===2&&fields.includes('backend: SQLITE')&&fields.includes('caching: false'),
                            'AuthMe did not retain the new SQLite registration settings');
                        check('authme-sqlite-cache-off');
                    }
                }
                check('plugin-hooks');
            }
            if(load) {
                run.load.push(await load.exerciseCrowd({connect,disconnect,say,wait,output:()=>output,secrets,reply,check,restart}));
            } else if(isolatedAuth) {
                authOnlyProof=await exerciseAuthOnly({restart,alice,connect,reply,wait,say,log:()=>output,
                    leave:disconnect,secret:secrets.get(alice),check});
                diagnostic.finish();
            } else if(mode==='essentials-play') {
                const {exerciseEssentials}=await import('./essentials-play.mjs');
                // Reuse the last connected player after all existing restart checks.
                async function leave(c) {
                    if(restart&&c.name===alice) {
                        assert.equal(clients.size,1);
                        afkPickup=await exerciseAfkPickup({c,say,wait,output:()=>output});
                    }
                    await disconnect(c);
                }
                disposalGui=await exerciseEssentials({connect,disconnect:leave,reply,consoleReply,wait,say,grant,check,
                    restart,alice,bob,output:()=>output,commandVisibility});
            } else {
                let c=await connect(alice);
                if (auth) {
                    await restrictions(c,restart?'restart':'fresh');
                    await unlock(c,!restart);
                    check(restart?'login-saved-account':'register-login');
                    diagnostic.step('unlocked-actions');
                    await ordinary(c);
                    diagnostic.finish();
                }
                if (!mode.startsWith('cmilib')) await essentials(c);
                if (mode==='essentials') experienceProof=await exerciseExperience({c,restart,say,wait,output:()=>output});
                if (auth && !restart) {
                    diagnostic.begin('relogin',1,c);
                    if(mode==='full-utility') {
                        diagnostic.step('change-password');
                        // Use a new synthetic password for logout, reconnect and restart.
                        // Keep both in the redaction set until the last log is checked.
                        const before=secrets.get(c.name),after=randomBytes(12).toString('hex');
                        assert.notEqual(before,after);
                        secrets.set('previous',before);
                        secrets.set(c.name,after);
                        await reply(c,'changepassword '+before+' '+after,/Password changed successfully!/i,'change password');
                        check('player-password-changed');
                    }
                    diagnostic.step('logout');
                    await authTrees?.beforeLogout();
                    await reply(c,'logout',/Logged out successfully/i,'logout');
                    await restrictions(c,'logout');
                    await unlock(c,false);
                    diagnostic.step('balance');
                    await balance(c,pair?55:75);
                    check('logout-login');
                    diagnostic.step('disconnect');
                    await disconnect(c);
                    await delay(800);
                    c=await connect(alice,'reconnect');
                    await restrictions(c,'reconnect');
                    await unlock(c,false);
                    diagnostic.step('balance');
                    await balance(c,pair?55:75);
                    check('reconnected-new-session');
                    diagnostic.finish();
                }
                if(library) await exerciseLibrary(c);
                await disconnect(c);
            }
            await consoleReply('list','There are 0 of a max of');
            await consoleReply('save-all flush','Saved the game');
            if(settleBeforeStop) {
                const idle=await settle();
                (run.settled??=[]).push({restart,...idle});
                console.log('Settled before stop',restart?'restart':'initial',idle.ticks,'ticks',idle.elapsedMs,'ms');
            }
            check('drained-and-saved');
        } catch(error) {
            diagnostic?.fail(!closed);
            throw error;
        } finally {
            for(const c of clients){c.leaving=true;c.bot.end('cleanup')}
            if(child&&!closed) {
                say('stop');
                const timeout=setTimeout(()=>{errors.push('shutdown timeout');child.kill()},95000);
                await exit;
                clearTimeout(timeout);
            }
            fs.writeFileSync(file('server.properties'),original);
            assert.deepEqual(regular('server.properties'),original);
            if(containsSecret(output))throw Error('private test input in console');
            fs.writeFileSync(file('test-results/'+(restart?'restart':'initial')+'.log'),safe(output),{flag:'wx'});
        }
        inspect();
        assert.equal(code,0);
        assert.deepEqual(errors,[]);
        assert.deepEqual(JSON.parse(regular('ops.json')),[]);
        for(const marker of ['Soil plugin runtime closed','All dimensions are saved'])assert.ok(output.includes(marker),marker);
        if(auth) {
            assert.ok(regular('plugins/AuthMe/authme.db').subarray(0,15).toString()==='SQLite format 3');
            for(const name of ['latest.log','debug.log']) {
                if(fs.existsSync(file('logs/'+name)))assert.ok(!containsSecret(regular('logs/'+name)),'private input in game log');
            }
        }
        const warnings=output.split(knownPlatform).length-1;
        assert.equal(warnings,mode.startsWith('cmilib')||isolatedAuth?0:1,'upstream platform warning count');
        const faults=output.replace(knownPlatform,'').split(/\r?\n/).filter(l=>
            /\/ERROR\]|^SEVERE:|^Exception in thread|^Caused by:|^java\..*(Error|Exception):|Plugin async tasks still running after shutdown timeout|did not accept the stop command|Soil does not implement|AuthMe state unavailable|[eE]rror occurred while enabling/.test(l));
        assert.equal(faults.length,0,'Unexpected server error. Inspect local test-results.');
        if (mode==='essentials-play' && !restart) {
            verifyDisposalGui(disposalGui);
            fs.writeFileSync(file('test-results/disposal-gui.json'),JSON.stringify(disposalGui,null,2)+'\n',{flag:'wx'});
        }
        if (mode.startsWith('cmilib')) {
            verifyCmiGui(cmiGui,output);
            fs.writeFileSync(file('test-results/gui-'+(restart?'restart':'initial')+'.json'),
                JSON.stringify(cmiGui,null,2)+'\n',{flag:'wx'});
        }
        if (isolatedAuth) {
            verifyAuthOnly(authOnlyProof,restart);
            fs.writeFileSync(file('test-results/authme-only-'+(restart?'restart':'initial')+'.json'),
                JSON.stringify(authOnlyProof,null,2)+'\n',{flag:'wx'});
        } else if (auth && !load) {
            assert.equal(authSelections.length,(restart?1:3)+(pair?1:0));
            fs.writeFileSync(file('test-results/held-'+(restart?'restart':'initial')+'.json'),
                JSON.stringify(authSelections,null,2)+'\n',{flag:'wx'});
        }
        if (mode==='essentials') {
            verifyExperience(experienceProof,restart);
            fs.writeFileSync(file('test-results/experience-'+(restart?'restart':'initial')+'.json'),
                JSON.stringify(experienceProof,null,2)+'\n',{flag:'wx'});
        }
        if (authTrees) {
            const proof=authTrees.finish();
            verifyAuthCommandProof(proof,restart);
            fs.writeFileSync(file('test-results/auth-commands-'+(restart?'restart':'initial')+'.json'),
                JSON.stringify(proof,null,2)+'\n',{flag:'wx'});
        }
        if (mode==='essentials' || (mode==='essentials-play' && restart)) {
            assert.equal(commandVisibility.length,mode==='essentials'?3:2);
            fs.writeFileSync(file('test-results/commands-'+(restart?'restart':'initial')+'.json'),
                JSON.stringify(commandVisibility,null,2)+'\n',{flag:'wx'});
        }
        check('clean-stop');
        run.starts.push({restart,checks,platformWarnings:warnings,code});
        console.log('PASS',mode,restart?'restart':'initial',checks.length,'milestones, platform warnings:',warnings);
    }
    await server(false);
    if(mode==='essentials-play') {
        // EssentialsX defers conversion when a new server has no userdata directory.
        // Keep the real message written on the first boot. Seed a separate legacy
        // mailbox on the other throwaway player while the server is stopped.
        const data='plugins/Essentials/userdata/';
        const accounts=fs.readdirSync(file(data)).filter(n=>/^[0-9a-f-]{36}\.yml$/i.test(n));
        assert.equal(accounts.length,2);
        const account=name=>data+accounts.find(n=>regular(data+n).toString().split(/\r?\n/).includes('last-account-name: '+name));
        const original=account(bob),legacy=account(alice);
        const message=regular(original).toString();
        assert.match(message,/^mail:\s*\n- legacy: false\r?$/m);
        assert.ok(message.includes('SoilSavedLetter'));
        assert.doesNotMatch(regular(legacy).toString(),/^mail:/m);
        const upgrades='plugins/Essentials/upgrades-done.yml';
        assert.doesNotMatch(regular(upgrades).toString(),/^updateUsersMailList: true/m);
        fs.appendFileSync(file(legacy),'\nmail:\n- SoilLegacyLetter\n');
        await withAfkPickupConfig(file,regular,()=>server(true));
        assert.match(regular(upgrades).toString(),/^updateUsersMailList: true/m);
        assert.match(regular(legacy).toString(),/^mail:\s*\n- legacy: true\r?$/m);
        assert.ok(!regular(original).toString().includes('SoilSavedLetter'),'cleared mailbox was saved');
        verifyAfkPickup(afkPickup);
        fs.writeFileSync(file('test-results/afk-pickup.json'),JSON.stringify(afkPickup,null,2)+'\n',{flag:'wx'});
    } else if(mode==='essentials-chat') {
        const name='plugins/Essentials/config.yml';
        const originalConfig=regular(name);
        const format="  format: '<{DISPLAYNAME}> {MESSAGE}'";
        assert.ok(originalConfig.toString().includes(format));
        const updated=originalConfig.toString().replace(format,"  format: '{TEAMPREFIX}<{DISPLAYNAME}> {MESSAGE}'");
        fs.writeFileSync(file(name),updated);
        try { await server(true); } finally { fs.writeFileSync(file(name),originalConfig); }
    } else await server(true);
    fs.writeFileSync(file('test-results/common.json'),JSON.stringify(run,null,2)+'\n',{flag:'wx'});
}
const [folder,profile,option,...extra]=process.argv.slice(2);
assert.ok(folder && profile && !extra.length && (option===undefined ||
    (option==='--settle-before-stop' && profiles.includes(profile))),
    'node plugin-bridge/test/common.mjs <fresh fixture> <profile> [--settle-before-stop]');
await test(folder,profile,option==='--settle-before-stop');

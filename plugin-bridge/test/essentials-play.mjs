// Real non-OP clients. Check the authoritative Forge inventory and abilities in
// addition to EssentialsX replies, then use the offline recipient's saved mail.
import assert from 'node:assert/strict';
import {setTimeout as delay} from 'node:timers/promises';
import {exerciseDisposal} from './disposal-gui.mjs';
import {assertRestartCommands} from './command-visibility.mjs';

export async function exerciseEssentials({connect,disconnect,reply,consoleReply,wait,say,grant,check,
        restart,alice,bob,output,commandVisibility}) {
    const sender=await connect(alice);
    const target=await connect(bob);
    if (restart) commandVisibility.push(...await assertRestartCommands(sender.commands,target.commands,wait));
    let disposal;
    async function tools(expected){
        const start=output().length;
        say('data get entity '+alice+' Inventory');
        const pattern=alice+' has the following entity data: [';
        await wait(()=>output().slice(start).includes(pattern),'inventory query');
        const inventory=output().slice(start).split(pattern)[1].split(/\r?\n/)[0];
        for(const kind of ['sword','shovel','pickaxe','axe']) {
            assert.equal(inventory.split('id: "minecraft:stone_'+kind+'"').length-1,expected,'count for '+kind+' in saved inventory');
        }
    }
    async function speak(marker,blocked){
        const from=sender.text.length;
        sender.bot.chat(marker);
        if(blocked) {
            await wait(()=>sender.text.slice(from).some(t=>/silenced|muted/i.test(t)),'mute response');
            await delay(500);
            for(const player of [sender,target])assert.ok(!player.chat.includes(marker),'muted delivery');
        } else {
            await wait(()=>target.chat.includes(marker),'unmuted chat delivery');
            assert.equal(target.chat.filter(line=>line===marker).length,1);
        }
    }
    if(!restart){
        // The stock EssentialsXSpawn configuration already grants one set to new players.
        await tools(1);
        await reply(sender,'kit tools',/do not have access/i,'kit requires permission');
        await tools(1);
        check('newcomer-kit-and-denied-command');
        for(const node of ['kit','kits.tools','gamemode','gamemode.creative','gamemode.survival',
                'speed','speed.walk','mail','mail.send'])await grant(sender,node);
        await grant(target,'mail');
        await reply(sender,'kit tools',/Received kit.*tools/i,'received starter kit');
        await reply(sender,'kit tools',/use that kit again/i,'kit cooldown');
        await tools(2);
        check('tools-kit-denial-grant-cooldown-and-inventory');
        await reply(sender,'essentials:gamemode creative',/game mode.*creative/i,'creative');
        await consoleReply('data get entity '+alice+' playerGameType','following entity data: 1');
        await reply(sender,'essentials:gamemode survival',/game mode.*survival/i,'survival');
        await consoleReply('data get entity '+alice+' playerGameType','following entity data: 0');
        check('native-gamemode-roundtrip');
        disposal=await exerciseDisposal({sender,reply,consoleReply,wait,say,grant});
        for(const [speed,expected] of [['0.5','0.05f'],['1','0.1f']]) {
            await reply(sender,'speed walk '+speed,/walking speed/i,'walk speed');
            await consoleReply('data get entity '+alice+' abilities.walkSpeed','following entity data: '+expected);
        }
        check('walk-speed-roundtrip');
        await consoleReply('essentials:mute '+alice,alice+' muted.');
        await speak('SoilRestrictedChat',true);
        await consoleReply('essentials:mute '+alice,alice+' unmuted.');
        await speak('SoilPublicChat',false);
        check('mute-blocked-and-released');
        await disconnect(target);
        const receipt=sender.text.length;
        await reply(sender,'mail send '+bob+' SoilSavedLetter',new RegExp('^'+bob+' has been sent the following mail'),'offline mail');
        assert.ok(sender.text.slice(receipt).includes('SoilSavedLetter'));
        check('mail-sent-to-offline-recipient');
    } else {
        await tools(2);
        check('kit-restored-on-restart');
        await reply(sender,'mail read',/SoilLegacyLetter/,'legacy text migrated to a mail record');
        await reply(target,'mail read',/SoilSavedLetter/,'read saved letter');
        check('migrated-text-and-preserved-modern-mail');
        await reply(target,'mail clear',/Mail cleared/i,'clear saved letter');
        await reply(target,'mail read',/do not have any mail/i,'empty inbox');
        await reply(target,'kit tools',/do not have access/i,'recipient did not inherit kit');
        check('mail-read-clear-and-separate-permissions');
        await disconnect(target);
    }
    await disconnect(sender);
    return disposal;
}

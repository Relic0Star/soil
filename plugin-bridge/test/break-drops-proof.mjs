import assert from 'node:assert/strict';

const stages=['suppress','normal','cancel','after'];
const events=log=>[...log.matchAll(/^INFO: WITNESS break drops ([^\r\n]*)\r?\n/gm)].map(m=>m[1]);
const at='12 64 12',stand='8.5 64 12.5';
const area='x=12.5,y=64.5,z=12.5,distance=..5';
const items='@e[type=minecraft:item,'+area+']',orbs='@e[type=minecraft:experience_orb,'+area+']';
const stone='@e[type=minecraft:item,'+area+',nbt={Item:{id:"minecraft:cobblestone",Count:1b}}]';
const seven='@e[type=minecraft:experience_orb,'+area+',nbt={Value:7s,Count:1}]';
// A failed assertion can leave a merged stack or orb. Only clean the fixture's
// output types in the area verified empty before the first break.
const cleanupTargets=['@e[type=minecraft:item,'+area+',nbt={Item:{id:"minecraft:cobblestone"}}]',
    '@e[type=minecraft:experience_orb,'+area+',nbt={Value:7s}]'];
const empty='unless data entity SoilTester Inventory[0] ';
const clear='unless entity '+items+' unless entity '+orbs+' ';
const tool=damage=>'if data entity SoilTester Inventory[{Slot:0b,id:"minecraft:diamond_pickaxe",Count:1b,'+
    'tag:{Damage:'+damage+',Enchantments:[{id:"minecraft:efficiency",lvl:7s}]}}] unless data entity SoilTester Inventory[1] ';
const here=(pos,mode)=>'positioned '+pos+' if entity @a[name=SoilTester,distance=..0.05,gamemode='+mode+
    ',nbt={SelectedItemSlot:0}] ';

export function verifyBreakDrops(proof,log) {
    assert.deepEqual(events(log+'\n'),stages);
    assert.deepEqual(proof,{events:stages,items:[0,1,0,1],orbs:[1,0,0,0],experience:7,
        damage:[1,2,2,3],remainingStone:[false,false,true,false],restored:true});
}

// Use a separate stone, four blocks from the player. Count entities as well
// as checking the exact stack / orb NBT so a merged duplicate cannot pass.
export async function exerciseBreakDrops({bot,say,chat,until,positions,nextSequence,log}) {
    const wait=(fn,label)=>until(fn,'break drops '+label,10000,false);
    const tell=text=>'tellraw SoilTester '+JSON.stringify({text:'SoilDrops '+text});
    const lines=from=>chat.slice(from).filter(m=>!m.overlay).map(m=>m.text);
    async function fence(label,conditions,cleanup=[]) {
        const start=chat.length;
        say('execute '+conditions+'run '+tell(label));
        for (const selector of cleanup) say('execute if entity '+selector+' run kill '+selector);
        await wait(()=>lines(start).includes('SoilDrops '+label),label);
    }
    async function move(pos) {
        const start=positions.length;
        say('tp SoilTester '+pos);
        const [x,y,z]=pos.split(' ').map(Number);
        await wait(()=>positions.slice(start).some(p=>Math.hypot(p.x-x,p.y-y,p.z-z)<0.01),'arrival '+pos);
    }

    const previous=positions.at(-1);
    assert.ok(previous && !(previous.flags&7));
    const origin=[previous.x,previous.y,previous.z].map(n=>n.toFixed(6)).join(' ');
    const floor='8 63 12',support='12 63 12';
    const pristine='if block '+floor+' air if block '+support+' air if block '+at+' air ';
    const proof={events:[],items:[],orbs:[],experience:7,damage:[],remainingStone:[],restored:false};
    await fence('ready',here(origin,'creative')+pristine+empty+clear);
    try {
        say('setblock '+floor+' bedrock keep');
        say('setblock '+support+' bedrock keep');
        await move(stand);
        say('gamemode survival SoilTester');
        // Instant mining without changing the player's effects. The pick has no
        // Unbreaking, Fortune or Silk Touch, so damage and output are deterministic.
        say('item replace entity SoilTester hotbar.0 with minecraft:diamond_pickaxe'+
            '{Damage:0,Enchantments:[{id:"minecraft:efficiency",lvl:7s}]}');
        const player=here(stand,'survival');
        let damage=0;
        for (const [i,stage] of stages.entries()) {
            if (stage!=='after') say('setblock '+at+' stone keep');
            await fence('ready '+stage,player+'if block '+at+' stone '+tool(damage)+clear);
            bot.write('block_dig',{status:0,location:{x:12,y:64,z:12},face:4,sequence:nextSequence()});
            await wait(()=>events(log()).length>i,stage+' callback');
            proof.events=events(log());
            assert.deepEqual(proof.events,stages.slice(0,i+1));

            const cancelled=stage==='cancel',drops=stage==='normal'||stage==='after';
            if (!cancelled) damage++;
            const start=chat.length;
            say('execute as '+items+' run '+tell('item '+stage));
            say('execute as '+orbs+' run '+tell('orb '+stage));
            // Keep readback and cleanup in the same console batch. In particular,
            // a successful first break must produce a 7-point orb but no item.
            await fence('mined '+stage,player+'if block '+at+(cancelled?' stone ':' air ')+tool(damage)+
                (drops?'if entity '+stone+' ':'')+(i===0?'if entity '+seven+' ':''),cleanupTargets);
            const seen=lines(start);
            proof.items.push(seen.filter(t=>t==='SoilDrops item '+stage).length);
            proof.orbs.push(seen.filter(t=>t==='SoilDrops orb '+stage).length);
            proof.remainingStone.push(cancelled);
            proof.damage.push(damage);
            assert.equal(proof.items[i],drops?1:0,stage+' item count');
            assert.equal(proof.orbs[i],i===0?1:0,stage+' orb count');
        }
    } finally {
        say('gamemode creative SoilTester');
        say('execute if data entity SoilTester Inventory[{Slot:0b,id:"minecraft:diamond_pickaxe"}] '+
            'run item replace entity SoilTester hotbar.0 with minecraft:air');
        for (const selector of cleanupTargets) say('execute if entity '+selector+' run kill '+selector);
        await move(origin);
        for (const pos of [at,floor,support])
            say('execute if block '+pos+(pos===at?' stone':' bedrock')+' run setblock '+pos+' air');
    }
    await fence('restored',here(origin,'creative')+pristine+empty+clear);
    proof.restored=true;
    verifyBreakDrops(proof,log());
    return proof;
}

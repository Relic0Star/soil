import assert from 'node:assert/strict';

// The first three level costs are 7, 9 and 11 points. Leave a fractional
// level in the save so the next login has to restore all three fields.
const saved={level:2,total:22,bar:Math.fround(6/11)};
const initial=[
    ['set',17,{level:2,total:17,bar:Math.fround(1/11)}],
    ['give',10,{level:3,total:27,bar:0}],
    ['take',5,saved]
];
const resumed=[['login',null,saved],['reset',null,{level:0,total:0,bar:0}]];

// Attach before the first teleport so a later command cannot stand in for
// the experience packet sent when the saved player joins.
export function observeExperience(bot) {
    const packets=[];
    bot.on('experience',({level,totalExperience,experienceBar})=>{
        packets.push({level,total:totalExperience,bar:experienceBar});
    });
    return packets;
}

export function verifyExperience(proof,restart) {
    assert.equal(typeof restart,'boolean');
    const steps=(restart?resumed:initial).map(([action,amount,state])=>({
        action,amount,nbt:state,packet:state
    }));
    assert.deepEqual(proof,{version:'2.21.2',restart,steps});
}

export async function exerciseExperience({c,restart,say,wait,output}) {
    const {name,experience}=c;
    const proof={version:'2.21.2',restart,steps:[]};
    const plain=text=>text.replaceAll(/§.|\x1b\[[0-9;]*m/g,'');
    async function read(field) {
        const from=output().length,marker=name+' has the following entity data: ';
        say('data get entity '+name+' '+field);
        let match;
        // Wait for the newline. A stdout chunk may end halfway through a float.
        await wait(()=>match=/^([^\r\n]+)\r?\n/.exec(plain(output().slice(from)).split(marker)[1]??''),
            'native experience '+field);
        const value=match[1].trim();
        if (field==='XpP') {
            assert.match(value,/^\d+(?:\.\d+)?f$/);
            return Math.fround(Number(value.slice(0,-1)));
        }
        assert.match(value,/^\d+$/);
        return Number(value);
    }
    for (const [action,amount,state] of restart?resumed:initial) {
        const login=action==='login',before=experience.length;
        if (!login) {
            const from=output().length;
            say('essentials:exp '+action+' '+name+(amount===null?'':' '+amount));
            await wait(()=>plain(output().slice(from)).includes('now has '+state.total+' exp.'),
                'EssentialsX exp '+action+' acknowledgement');
        }
        const nbt={level:await read('XpLevel'),total:await read('XpTotal'),bar:await read('XpP')};
        assert.deepEqual(nbt,state,action+' native experience');
        if (login) assert.deepEqual(experience[0],state,'saved experience on join');
        else await wait(()=>experience.length>before && experience.at(-1).total===state.total,
            'fresh experience packet after '+action);
        const packet=experience.at(-1);
        assert.deepEqual(packet,state,action+' client experience');
        proof.steps.push({action,amount,nbt,packet});
    }
    verifyExperience(proof,restart);
    return proof;
}

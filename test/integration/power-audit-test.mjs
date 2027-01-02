// Read-only negative controls. Input is a pair of real, completed two-boot reports.
import assert from 'node:assert/strict';
import fs from 'node:fs';
import {compare as machines} from './mekanism-machine.mjs';
import {compare as networks} from './storage-network.mjs';
import {compare as crusherPipe} from './crusher-pipe.mjs';

const [kind,control,strict,...rest]=process.argv.slice(2);
const comparators={machines,networks,'crusher-pipe':crusherPipe};
assert.ok(Object.hasOwn(comparators,kind)&&control&&strict&&!rest.length,
    'node test/integration/power-audit-test.mjs machines|networks|crusher-pipe <baseline.json> <strict.json>');
const reports=[control,strict].map(file=>JSON.parse(fs.readFileSync(file,'utf8')));
const compare=comparators[kind];
compare(...reports);
const changes=kind==='machines'?[
    ([a])=>a.detached.removed--,
    ([a])=>a.detached.unloaded--,
    ([a])=>a.working.machines[1].fe++,
    ([a])=>a.held.tick=a.before.tick+39,
    ([a])=>a.final.machines[2].progress=0,
    ([a])=>a.audit[1].items[0].Item.tag.shipment='other',
    ([,b])=>b.before.machines[0].input++,
    ([,b])=>b.after.tick=b.powered.tick+149,
    ([,b])=>b.audit[3].energy[0].stored='526',
    ([,b])=>b.audit[0].items[0].Item.Count++
]:kind==='networks'?[
    ([a])=>a.blockedTicks=44,
    ([a])=>a.energy.depleted[0]=1,
    ([a])=>a.energy.end[0]=a.energy.start[0]-1,
    ([,b])=>b.linkBlockedTicks=44,
    ([,b])=>b.links.splice(1,1),
    ([,b])=>b.placements.pop(),
    ([,b])=>b.energy.connected[1]=b.energy.start[1]-1,
    ([,b])=>b.energy.end[2]=b.energy.held[2]-1,
    ([,b])=>b.audit.cables[0].up='false',
    ([,b])=>b.audit.inventories[1].items[0].tag.route.lane=3
]:[
    ([a])=>a.detached.removed--,
    ([a])=>a.audit.lanes[1].extracting[5]=0,
    ([a])=>a.audit.lanes[2].items[0].Item.tag.shipment='other',
    ([a])=>a.audit.lanes[0].receiver[1].Count--,
    ([a])=>a.audit.deliveredSand=a.audit.physicalSand,
    ([,b])=>b.before.machines[0].output=0,
    ([,b])=>b.released.machines[2].fe++,
    ([,b])=>b.released.machines[1].output++,
    ([,b])=>b.audit.drops++,
    ([,b])=>b.audit.lanes[3].receiver[1].Count++
];
for(const change of changes)for(const index of [0,1]){
    const pair=structuredClone(reports);
    change(pair[index].runs);
    assert.throws(()=>compare(...pair),assert.AssertionError);
}
console.log('PASS',kind,changes.length*2,'rejected records');

import assert from 'node:assert/strict';

// Both normal-world modes prepare the same seed, platforms and destinations.
// The measured switch is made after temporary preparation tickets are gone.
export function crowdTerrain(kind,route,layout,mode,current) {
    if(kind==='flat')return {terrain:'flat',view:4,floor:-60};
    assert.ok(current && (kind==='normal4'||kind==='normal6') && route==='prepare' &&
        layout==='soak' && (mode==='auto'||mode==='off'),
        'Normal terrain requires the current core, prepare, soak and auto or off');
    return {terrain:'normal',view:kind==='normal4'?4:6,floor:300};
}
export function terrainProperties(source,plan) {
    if(plan.terrain==='flat')return source;
    const lines=source.split(/\r?\n/);
    const changes=new Map([
        ['level-type=minecraft\\:flat','level-type=minecraft\\:normal'],
        ['generate-structures=false','generate-structures=true'],
        ['spawn-npcs=false','spawn-npcs=true'],
        ['view-distance=4','view-distance='+plan.view],
        ['simulation-distance=4','simulation-distance='+plan.view]
    ]);
    for(const key of changes.keys()){
        const prefix=key.slice(0,key.indexOf('=')+1);
        assert.deepEqual(lines.filter(s=>s.startsWith(prefix)),[key]);
    }
    assert.equal(lines.filter(s=>s.startsWith('generator-settings=')).length,1);
    return lines.filter(s=>!s.startsWith('generator-settings=')).map(s=>changes.get(s)??s).join('\n');
}
export async function createPlatforms(destinations,barrier) {
    const checks=[],expected=[];
    const samples=[[-16,-1],[12,20],[0,0],[-16,2],[10,19]];
    for(const [i,[x,z]] of destinations.entries()){
        const answer=await barrier(
            'fill '+[x-16,300,z-1,x+12,308,z+20].join(' ')+' minecraft:air',
            'fill '+[x-16,299,z-1,x+12,299,z+20].join(' ')+' minecraft:stone');
        assert.doesNotMatch(answer,/not loaded|not in the world|too many blocks|outside of the world/i);
        for(const [j,[dx,dz]] of samples.entries()){
            const token='SOIL_PLATFORM_'+i+'_'+j+'_OK';
            expected.push(token);
            checks.push('execute if block '+[x+dx,299,z+dz].join(' ')+' minecraft:stone run say '+token);
        }
    }
    const report=await barrier(...checks);
    const replies=[...report.matchAll(/\[Server\] (SOIL_PLATFORM_\d+_\d+_OK)\b/g)].map(m=>m[1]);
    assert.deepEqual(replies.sort(),expected.sort(),'missing or duplicate platform confirmation');
}

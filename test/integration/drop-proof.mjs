// Keep the live assertions and the two offline report readers in agreement.
// The mounted passenger is sampled after the timed, four-basin interval.
import assert from 'node:assert/strict';

export function verifyDrops(row,initial,regional,regionalAnimals=regional) {
    const keys=['elapsed','regionalDropTicks','modItemTicks','modItemWrongOwner',
        'frictionDrops','frictionCalls','frictionWrongOwner','fluidDrops','fluidCalls','fluidWrongOwner',
        'expires','expireWrongOwner','falls','extinguishes','pushes','propertyWrongOwner',
        'swaps','restores','limits','limitWrongOwner','mergeHeads','mergeReturns','mergeWrongOwner',
        'mountedTicks','mountedWrongOwner','ignitions','fireChecks','fireWrongOwner',
        'contacts','contactWrongOwner','speeds','speedWrongOwner','shapes','shapeWrongOwner',
        'typeReads','typeWrongOwner','wades','wetChecks','animalFriction','travelWrongOwner',
        'drownChecks','drownWrongOwner','wetBreaths','dryBreaths','breathWrongOwner',
        'wallChecks','wallShapes','wallWrongOwner','equips','unequips','equipmentWrongOwner','attributeReads','attributeEvents',
        'pathSamples','pathRegional','pathCases','pathCallbacks','pathWrongOwner','pathMismatches'];
    for(const key of keys) {
        assert.ok(Number.isSafeInteger(row[key])&&row[key]>=0,'missing or invalid '+key);
        if(key.endsWith('WrongOwner'))assert.equal(row[key],0,key);
    }
    assert.ok(row.elapsed>0);
    assert.equal(row.modItemTicks,row.elapsed,'duplicate or missing custom item update');
    assert.equal(row.frictionDrops,32);
    assert.ok(row.frictionCalls>=row.frictionDrops);
    assert.equal(row.fluidDrops,4);
    assert.equal(row.fluidCalls,4*row.elapsed,'one movement per submerged item per tick');
    assert.equal(row.expires,row.fluidCalls,'each shortened lifetime must fire one Forge expiration');
    for(const key of ['falls','extinguishes','pushes'])
        assert.equal(row[key],2*row.fluidCalls,'expected one fluid scan in each of baseTick and tick for '+key);
    assert.equal(row.ignitions,row.elapsed,'one mid-movement ignition per tick');
    assert.equal(row.fireChecks,2*row.ignitions,'separate movement sound and fire checks');
    assert.equal(row.wades,4*row.elapsed,'each immersed pig must use the custom travel method once');
    assert.equal(row.wetChecks,2*row.wades,'body and living tick extinguish queries');
    assert.equal(row.animalFriction,4*row.elapsed,'each grounded sheep must query pad friction once');
    assert.equal(row.drownChecks,row.wades,'each immersed pig must query the eye fluid once');
    assert.equal(row.wetBreaths,row.wades,'each immersed pig must post one breathing event per tick');
    assert.equal(row.dryBreaths,row.animalFriction,'each dry sheep must post one breathing event per tick');
    assert.equal(row.wallChecks,row.dryBreaths,'each dry sheep must test the eye block once per tick');
    assert.equal(row.wallShapes,row.wallChecks,'each eye block must supply its dynamic shape once');
    assert.equal(row.equips,4,'each dry sheep must equip the test stack once');
    assert.equal(row.unequips,row.equips,'all removed stacks must be reported');
    assert.equal(row.attributeReads,2*row.equips,'both current and previous stacks must provide attributes');
    assert.equal(row.attributeEvents,row.attributeReads,'one Forge modifier event per attribute read');
    assert.ok(row.pathSamples>=4&&row.pathSamples<=8,'expected one sample per pen and execution mode');
    assert.ok(row.pathRegional<=4&&row.pathSamples-row.pathRegional<=4,'unexpected path sample distribution');
    if(regionalAnimals)assert.ok(row.pathRegional>=2,'no independent regional path samples');
    else assert.equal(row.pathRegional,0,'regional path sample in serial control');
    assert.equal(row.pathCases,6*row.pathSamples,'incomplete path query matrix');
    assert.equal(row.pathCallbacks,12*row.pathSamples,'missing or repeated path callback');
    assert.equal(row.pathMismatches,0,'path result, order, arguments or cursor changed');
    assert.ok(row.contacts>=32&&row.shapes>=row.contacts&&row.speeds>=row.animalFriction,'incomplete contact observations');
    assert.ok(row.typeReads>=3*row.fluidCalls,'missing fluid type supplier observations');
    assert.equal(row.swaps,row.restores,'a transient stack replacement survived expiration');
    assert.equal(row.limits,row.swaps,'unexpected stack limit callback count');
    assert.equal(row.mergeHeads,row.mergeReturns,'reentered or cancelled vanilla merge search');
    if(initial)assert.ok(row.swaps>0&&row.mergeHeads>0,'missing merge and stack limit control');
    assert.ok(row.mountedTicks>0,'missing nested passenger tick');
    if(regional)assert.ok(row.regionalDropTicks>row.fluidCalls,'no regional apple updates');
    else assert.equal(row.regionalDropTicks,0,'unexpected worker item tick');
    return Object.fromEntries(keys.map(k=>[k,row[k]]));
}

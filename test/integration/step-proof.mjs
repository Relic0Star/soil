import assert from 'node:assert/strict';

// regionforge status reports the entire actor phase, including ordinary
// LivingEntity updates before and after the step probe executes.
export function stepWindow(before,after) {
    for(const k of ['animalTicks','ownerCalls','itemTicks','orbTicks','fallingTicks']) {
        assert.ok(Number.isSafeInteger(before[k])&&before[k]>=0,k);
        assert.ok(Number.isSafeInteger(after[k])&&after[k]>=before[k],k);
    }
    for(const k of ['itemTicks','orbTicks','fallingTicks'])assert.equal(after[k],before[k],k);
    return {animalTicks:after.animalTicks-before.animalTicks,handoffs:after.ownerCalls-before.ownerCalls};
}

export function checkStepWindow({animalTicks,handoffs},parallel,events) {
    assert.ok(Number.isSafeInteger(handoffs)&&handoffs>=0);
    if(!parallel) {
        assert.equal(animalTicks,0);
        assert.equal(handoffs,0);
        return 0;
    }
    assert.ok(Number.isSafeInteger(animalTicks)&&animalTicks>=16&&animalTicks%16===0,'incomplete cow updates');
    // In a modded world ActorTravelMixin forwards both living breath and
    // equipment detection to the owner on every regional animal update.
    // The idle control measures the same animals without invoking rfsteps.
    const protectedCalls=2*animalTicks;
    assert.ok(Number.isSafeInteger(protectedCalls));
    const remaining=handoffs-protectedCalls;
    // 12 audible cows with 16 pairs and two single-effect controls, plus
    // 4 silent cows with 17 events. Keep the original ambient allowance.
    const expected=events?12*(16+2)+4*17:0;
    assert.ok(remaining>=expected&&remaining<=expected+16,
        'expected '+expected+' calls plus at most 16 ambient sounds, got '+remaining);
    return remaining;
}

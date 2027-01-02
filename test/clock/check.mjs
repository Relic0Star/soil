// Offline verification of ClockCancelProbe stdout. No Forge installation needed.
import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';

const tasks = 8192, budget = 512, warmups = 5, samples = 15;
const scenes = [[1, tasks], [256, tasks], [tasks, tasks], [tasks, 1]];
const nonnegative = n => Number.isSafeInteger(n) && n >= 0;

function verify(row, label, round, [cells, cancellations], baseline) {
    const expected = {
        round, warmup: round < 0, seed: 0x5eed + round, cells, tasks, cancellations, budget,
        pendingFinal: 0, callbacks: tasks, ownerCallbacks: tasks, cancelledCallbacks: cancellations,
        cancelledCommits: 0, commits: tasks - cancellations
    };
    for (const [key, value] of Object.entries(expected))
        assert.equal(row[key], value, `${label} ${key}`);

    const {drainNs, pendingByDrain, firstPending, firstReady} = row;
    assert.deepEqual(Object.keys(row).sort(), [...Object.keys(expected), 'cancelNs', 'firstDrainNs',
        'totalDrainNs', 'drainNs', 'firstReady', 'firstPending', 'pendingByDrain'].sort(), `${label} fields`);
    assert.ok(Array.isArray(drainNs) && drainNs.length > 0 && drainNs.length <= 2 * tasks
        && drainNs.every(nonnegative), `${label} drainNs`);
    assert.ok(nonnegative(row.cancelNs) && nonnegative(row.totalDrainNs), `${label} timing`);
    assert.equal(row.firstDrainNs, drainNs[0], `${label} firstDrainNs`);
    assert.equal(row.totalDrainNs, drainNs.reduce((a, b) => a + b, 0), `${label} totalDrainNs`);

    // Both workers are blocked, so each drop in pending counts only owner-delivered cancellations.
    assert.ok(Array.isArray(pendingByDrain) && pendingByDrain.length === drainNs.length,
        `${label} pendingByDrain`);
    const survivors = tasks - cancellations;
    let previous = tasks;
    for (const [i, pending] of pendingByDrain.entries()) {
        assert.ok(nonnegative(pending) && pending >= survivors && previous > survivors
            && pending <= previous && previous - pending <= budget, `${label} drain ${i + 1} pending`);
        if (baseline) assert.equal(pending, Math.max(survivors, previous - budget), `${label} baseline drain ${i + 1}`);
        previous = pending;
    }
    assert.equal(previous, survivors, `${label} undelivered cancellations`);
    assert.equal(firstPending, pendingByDrain[0], `${label} firstPending`);
    assert.ok(nonnegative(firstReady) && firstReady <= firstPending - survivors, `${label} firstReady`);
    // The old scheduler sweeps every lane before delivering its first batch.
    if (baseline) assert.equal(firstReady, firstPending - survivors, `${label} baseline firstReady`);
}

function parse(text, variant) {
    const lines = text.trim().split(/\r?\n/);
    assert.equal(lines.length, (warmups + samples) * scenes.length, `${variant} row count`);
    const groups = scenes.map(() => []);
    for (const [i, line] of lines.entries()) {
        const label = `${variant} line ${i + 1}`;
        const round = Math.floor(i / scenes.length) - warmups;
        // The probe rotates scene order each round, including the negative warmup rounds.
        const index = ((round + i) % scenes.length + scenes.length) % scenes.length;
        let row;
        try { row = JSON.parse(line); }
        catch (error) { throw Error(`${label} invalid JSON: ${error.message}`); }
        verify(row, label, round, scenes[index], variant === 'baseline');
        if (round >= 0) groups[index].push(row);
    }
    return groups;
}

function stats(data) {
    const sorted = data.sort((a, b) => a - b);
    const n = sorted.length;
    return {
        median: (sorted[Math.floor((n - 1) / 2)] + sorted[Math.floor(n / 2)]) / 2,
        p95: sorted[Math.ceil(0.95 * n) - 1],
        max: sorted[n - 1]
    };
}

function summarize(rows) {
    const result = {drains: stats(rows.map(row => row.drainNs.length))};
    for (const key of ['cancelNs', 'firstDrainNs', 'totalDrainNs', 'firstReady', 'firstPending'])
        result[key] = stats(rows.map(row => row[key]));
    return result;
}

function compare(before, after) {
    const baseline = parse(before, 'baseline'), candidate = parse(after, 'candidate');
    assert.notDeepEqual(candidate, baseline, 'Duplicate baseline and candidate measurements');
    return {
        tasks, budget, warmupsPerScene: warmups, samplesPerScene: samples, p95Method: 'nearest rank',
        scenes: scenes.map(([cells, cancellations], i) => ({
            cells, cancellations, baseline: summarize(baseline[i]), candidate: summarize(candidate[i])
        }))
    };
}

function selfTest() {
    const rows = [];
    for (let round = -5; round < 15; round++) {
        const order = [[1, 8192], [256, 8192], [8192, 8192], [8192, 1]];
        for (let i = 0; i < (round + 8) % 4; i++) order.push(order.shift());
        for (const [cells, cancellations] of order) {
            const n = cancellations === 1 ? 1 : 16;
            const t = round < 0 ? 1000 : 15 - round;
            rows.push({
                round, warmup: round < 0, seed: 24301 + round, cells, tasks: 8192, cancellations, budget: 512,
                cancelNs: t * 2, firstDrainNs: t, totalDrainNs: n * t, drainNs: Array(n).fill(t),
                firstReady: n === 1 ? 0 : 7680, firstPending: n === 1 ? 8191 : 7680,
                pendingByDrain: n === 1 ? [8191] : Array.from({length: 16}, (_, i) => 7680 - 512 * i),
                pendingFinal: 0, callbacks: 8192, ownerCallbacks: 8192, cancelledCallbacks: cancellations,
                cancelledCommits: 0, commits: 8192 - cancellations
            });
        }
    }
    const jsonl = data => data.map(row => JSON.stringify(row)).join('\r\n') + '\r\n';
    const baseline = jsonl(rows);
    const candidate = rows.map(row => ({...row, firstReady: 0, cancelNs: row.cancelNs * 2}));
    const report = compare(baseline, jsonl(candidate));
    assert.deepEqual(report.scenes[0].baseline.firstDrainNs, {median: 8, p95: 15, max: 15});
    assert.equal(report.scenes[0].baseline.totalDrainNs.median, 128);
    assert.equal(report.scenes[3].candidate.cancelNs.median, 32);
    assert.deepEqual(stats(Array.from({length: 20}, (_, i) => 20 - i)), {median: 10.5, p95: 19, max: 20});
    assert.throws(() => compare(baseline, baseline));
    assert.throws(() => compare(jsonl(candidate), baseline));
    assert.throws(() => compare(baseline, jsonl(candidate.slice(1))));
    assert.throws(() => compare(baseline, jsonl([candidate[1], ...candidate.slice(1)])));
    for (const edit of [
        {trial: 7}, {round: 7}, {seed: 0}, {warmup: false}, {tasks: 8191}, {budget: 513},
        {firstPending: 8192}, {firstReady: 7681}, {drainNs: []}, {callbacks: 8193},
        {pendingByDrain: [7680, 7167, ...candidate[1].pendingByDrain.slice(2)]},
        {ownerCallbacks: 8191}, {cancelledCallbacks: 1}, {cancelledCommits: 1}, {commits: 1},
        {pendingFinal: 1}, {totalDrainNs: 1}, {firstDrainNs: -1}, {cancelNs: null}
    ]) {
        const bad = candidate.slice();
        bad[1] = {...bad[1], ...edit};
        assert.throws(() => compare(baseline, jsonl(bad)), JSON.stringify(edit));
    }
    console.log('Clock cancellation checker self-test passed.');
}

const args = process.argv.slice(2);
if (args.length === 1 && args[0] === '--self-test') selfTest();
else if (args.length === 2)
    console.log(JSON.stringify(compare(...args.map(file => readFileSync(file, 'utf8'))), null, 2));
else throw Error('node test/clock/check.mjs --self-test | <baseline.jsonl> <candidate.jsonl>');

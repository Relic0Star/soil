// Offline reader for one ClockPressureProbe JSONL file.
import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';

const tasks = 8192, budget = 512, iterations = 8192;
const sum = values => values.reduce((a, b) => a + b, 0);

function stats(values) {
    const ordered = [...values].sort((a, b) => a - b), n = ordered.length;
    return {
        median: (ordered[(n - 1) >> 1] + ordered[n >> 1]) / 2,
        p95: ordered[Math.ceil(95 * n / 100) - 1], max: ordered[n - 1]
    };
}

function summarize(rows) {
    const result = {rounds: rows.length, callbacks: sum(rows.map(row => row.callbacks)),
        drains: sum(rows.map(row => row.passes))};
    // Pool individual drains separately from the distribution of per-round totals and tails.
    for (const key of ['drainNs', 'callbacksByDrain', 'passes', 'totalDrainNs', 'p95DrainNs', 'maxDrainNs'])
        result[key] = stats(rows.flatMap(row => row[key]));
    return result;
}

function check(text) {
    const lines = text.trim().split(/\r?\n/);
    assert.equal(lines.length, 80, 'Expected 20 rounds with both modes in both phases');
    const report = {tasks, budget, iterations, warmupsPerMode: 5, p95Method: 'nearest rank',
        capture: {fixed: [], adaptive: []}, commit: {fixed: [], adaptive: []}};
    let checksum;
    for (const [i, line] of lines.entries()) {
        const row = JSON.parse(line), label = `line ${i + 1}`;
        const round = Math.floor(i / 4) - 5;
        const phase = ((round + Math.floor((i % 4) / 2)) & 1) ? 'commit' : 'capture';
        const mode = ((round + i) & 1) ? 'adaptive' : 'fixed';
        if (i % 4 === 0) checksum = row.checksum;
        assert.ok(Number.isSafeInteger(checksum) && Math.abs(checksum) <= tasks * 2 ** 31, `${label} checksum`);
        const expected = {round, warmup: round < 0, phase, mode, seed: (0x5eed + round) * tasks,
            tasks, budget, iterations, captures: tasks, commits: phase === 'commit' ? tasks : 0,
            callbacks: tasks, checksum};
        for (const [key, value] of Object.entries(expected)) assert.equal(row[key], value, `${label} ${key}`);
        const {passes, drainNs, callbacksByDrain} = row;
        assert.ok(Array.isArray(callbacksByDrain) && callbacksByDrain.length === passes
            && callbacksByDrain.every(n => Number.isInteger(n) && n > 0 && n <= budget
                && (mode === 'adaptive' || n === budget))
            && sum(callbacksByDrain) === tasks, `${label} quota or progress`);
        assert.ok(Array.isArray(drainNs) && drainNs.length === passes
            && drainNs.every(n => Number.isSafeInteger(n) && n >= 0)
            && Number.isSafeInteger(row.totalDrainNs), `${label} drainNs`);
        const {p95, max} = stats(drainNs);
        assert.equal(row.totalDrainNs, sum(drainNs), `${label} totalDrainNs`);
        assert.equal(row.p95DrainNs, p95, `${label} p95DrainNs`);
        assert.equal(row.maxDrainNs, max, `${label} maxDrainNs`);
        if (round >= 0) report[phase][mode].push(row);
    }
    for (const phase of [report.capture, report.commit])
        for (const mode of ['fixed', 'adaptive']) phase[mode] = summarize(phase[mode]);
    return report;
}

function selfTest() {
    const rows = [];
    for (let round = -5; round < 15; round++) {
        const odd = round % 2 !== 0;
        for (const phase of odd ? ['commit', 'capture'] : ['capture', 'commit'])
            for (const mode of odd ? ['adaptive', 'fixed'] : ['fixed', 'adaptive']) {
                const passes = mode === 'fixed' ? 16 : 32, t = round < 0 ? 999 : round + 1;
                rows.push({
                    round, warmup: round < 0, phase, mode, seed: (24301 + round) * 8192,
                    tasks: 8192, budget: 512, iterations: 8192, captures: 8192,
                    commits: phase === 'commit' ? 8192 : 0, callbacks: 8192, checksum: round - 100,
                    passes, totalDrainNs: passes * t + 1000, p95DrainNs: passes === 16 ? t + 1000 : t,
                    maxDrainNs: t + 1000, drainNs: [t + 1000, ...Array(passes - 1).fill(t)],
                    callbacksByDrain: Array(passes).fill(8192 / passes)
                });
            }
    }
    const run = data => check(data.map(row => JSON.stringify(row)).join('\r\n'));
    const report = run(rows);
    assert.deepEqual(report.capture.adaptive.p95DrainNs, {median: 8, p95: 15, max: 15});
    assert.equal(report.commit.fixed.totalDrainNs.median, 1128);
    assert.equal(report.commit.adaptive.callbacksByDrain.median, 256);
    assert.equal(report.commit.adaptive.callbacks, 122880);
    assert.equal(report.commit.fixed.drains, 240);
    assert.throws(() => run(rows.slice(1)));
    assert.throws(() => run([rows[1], ...rows.slice(1)]));
    assert.throws(() => run([rows[0], {...rows[0], mode: 'fixed'}, ...rows.slice(2)]));
    for (const edit of [
        {phase: 'capture'}, {mode: 'fixed'}, {seed: 0}, {checksum: 0}, {commits: 0}, {captures: 1},
        {round: 0}, {callbacks: 1}, {passes: 31}, {totalDrainNs: 1}, {p95DrainNs: 1999}, {maxDrainNs: 999},
        {callbacksByDrain: [513, 1, 254, ...Array(29).fill(256)]},
        {callbacksByDrain: [0, 512, ...Array(30).fill(256)]}, {callbacksByDrain: Array(32).fill(255)}
    ]) assert.throws(() => run([{...rows[0], ...edit}, ...rows.slice(1)]), JSON.stringify(edit));
    console.log('Clock pressure checker self-test passed.');
}

const [file] = process.argv.slice(2);
if (process.argv.length !== 3) throw Error('node test/clock/check-pressure.mjs --self-test | <pressure.jsonl>');
if (file === '--self-test') selfTest();
else console.log(JSON.stringify(check(readFileSync(file, 'utf8')), null, 2));

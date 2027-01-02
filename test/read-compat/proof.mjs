import assert from 'node:assert/strict';

export const readModes=Object.freeze(['control','supplier','storage']);
export const readConfig='workers=4\ncompatibility-profile=strict\ntrusted-mods=\nparallel-chunk-reads=true\n';
const core='regionforge-1.20.1-0.5.9.jar',probe='soilreadcompat.jar';

// All three mod variants observe writes. Only the two modified read paths
// change the tag, once, after it is loaded. Include both starts in the proof.
export function verifyReadFixtures(rows,modSha256) {
    assert.match(modSha256,/^[0-9a-f]{64}$/);
    assert.equal(rows.length,readModes.length);
    const variants=new Set();
    for(const [i,mode] of readModes.entries()) {
        const row=rows[i],hash=row.sha256[probe],control=mode==='control';
        assert.match(hash,/^[0-9a-f]{64}$/);
        assert.notEqual(hash,modSha256);
        variants.add(hash);
        assert.deepEqual(row,{mode,profile:mode,world:'rf-read-'+mode,mods:[core,probe],
            policy:readConfig.trim().split('\n'),sha256:{[core]:modSha256,[probe]:hash},runs:row.runs});
        assert.equal(row.runs.length,2);
        for(const run of row.runs) {
            const count=run.chunkDecodes;
            assert.ok(Number.isSafeInteger(count) && (control?count>0:count===0));
            assert.deepEqual(run,{raw:'original',result:control?'original':mode,writes:1,hooks:control?0:1,
                wrongThread:0,parallelReads:control,chunkDecodes:count,decodeErrors:0});
        }
    }
    assert.equal(variants.size,3,'Expected distinct control, supplier and storage test mods');
}

import assert from 'node:assert/strict';
import path from 'node:path';
import {execFileSync} from 'node:child_process';
import {fileURLToPath} from 'node:url';
import {inventoryJars,verifyInventoryPolicy} from './inventory-pack.mjs';
import {core} from './forge-logistics.mjs';

export function powerCommands(root,baseline){
    const java=process.env.JAVA_HOME?path.join(process.env.JAVA_HOME,'bin',process.platform==='win32'?'java.exe':'java'):'java';
    const check=fileURLToPath(new URL('../power-control/CheckCommands.java',import.meta.url));
    const installed=path.join(root,'mods',baseline?'rfpowercontrol.jar':'regionforgeprobe.jar');
    const current=fileURLToPath(new URL('../../build/regionforgeprobe.jar',import.meta.url));
    return JSON.parse(execFileSync(java,[check,installed,current,baseline?'baseline':'strict'],
        {encoding:'utf8',windowsHide:true}));
}

// Compare the same input pack, once with only the command shim and once
// with the standard Soil test probe. Each scenario also audits its own saves.
export function comparePower(base,strict){
    assert.deepEqual([base.mode,strict.mode],['baseline','strict']);
    assert.equal(base.policy,undefined);
    assert.deepEqual(strict.policy,['workers=4','trusted-mods=','compatibility-profile=strict']);
    const {'rfpowercontrol.jar':control,...reference}=base.sha256;
    const {[core]:soil,'regionforgeprobe.jar':probe,...pack}=strict.sha256;
    assert.deepEqual(Object.keys(pack).sort(),inventoryJars);
    for(const hash of [control,soil,probe,...Object.values(pack)])assert.match(hash,/^[0-9a-f]{64}$/);
    assert.deepEqual(reference,pack);
    assert.deepEqual(Object.keys(base.commands).sort(),['MachinePowerProbe','StorageNetworkProbe']);
    for(const hash of Object.values(base.commands))assert.match(hash,/^[0-9a-f]{64}$/);
    assert.deepEqual(base.commands,strict.commands);
    for(const report of [base,strict]){
        assert.deepEqual(report.mods,Object.keys(report.sha256).sort());
        assert.deepEqual(report.runs.map(r=>r.reopened),[false,true]);
        for(const row of report.runs){
            if(report.mode==='baseline'){
                assert.deepEqual([row.policy,row.blockedMods],[null,[]]);
            }else{
                verifyInventoryPolicy(row.policy,row.blockedMods);
                assert.deepEqual([row.errors,row.hopperTransfers,row.joinedMachineTicks],[0,0,0]);
            }
        }
    }
}

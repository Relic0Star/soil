// This module is called only after common.mjs has validated a fresh AuthMe fixture,
// including its complete list of JARs and the disposable-server marker.
import assert from 'node:assert/strict';
import {spawnSync} from 'node:child_process';
import fs from 'node:fs';
import path from 'node:path';

const cases=[
    ['missing-provider','plugins/AuthMe-5.7.0.jar','remove','Required AuthMe plugin'],
    ['duplicate-provider','plugins/AuthMe-5.7.0.jar','copy','Duplicate plugin name or provider: AuthMe'],
    ['missing-library','soil-libs/authme/injector-1.0.jar','remove','Missing or altered AuthMe library injector-1.0.jar'],
    ['modified-library','soil-libs/authme/injector-1.0.jar','damage','Missing or altered AuthMe library injector-1.0.jar'],
    ['extra-library','soil-libs/authme/injector-1.0.jar','copy','Unexpected AuthMe library soil-extra.jar']
];
export const rejectionLabels=cases.map(([name])=>name);

export function authFailures({root,original,inspect,regular,read,run}) {
    const file=name=>path.join(root,name);
    const win=process.platform==='win32';
    const java=process.env.JAVA_HOME?path.join(process.env.JAVA_HOME,'bin',win?'java.exe':'java'):'java';
    const rejected=[];
    const options=read('../test/integration/server.properties');
    for(const key of ['server-ip=127.0.0.1','server-port=0','online-mode=true','enable-rcon=false','enable-query=false'])
        assert.ok(options.split(/\r?\n/).includes(key));
    assert.equal(run.mode,'authme');
    for(const [label,name,mutation,reason] of cases) {
        inspect();
        const saved=regular(name),target=file(name),extra=path.join(path.dirname(target),'soil-extra.jar');
        const backup=file('test-results/'+label+'.saved');
        assert.ok(!fs.lstatSync(extra,{throwIfNoEntry:false}));
        assert.ok(!fs.lstatSync(backup,{throwIfNoEntry:false}));
        if(mutation==='copy') fs.copyFileSync(target,extra,fs.constants.COPYFILE_EXCL);
        else fs.renameSync(target,backup);
        let result;
        try {
            if(mutation==='damage') fs.writeFileSync(target,'fixture',{flag:'wx'});
            fs.writeFileSync(file('server.properties'),options);
            result=spawnSync(java,['-Xms384m','-Xmx1536m','-XX:ActiveProcessorCount=4','-Duser.language=en',
                '-Dfile.encoding=UTF-8','-Dforge.disableUpdateChecker=true',
                '@libraries/net/minecraftforge/forge/1.20.1-47.4.32/'+(win?'win':'unix')+'_args.txt','nogui'],
                {cwd:root,windowsHide:true,timeout:135000,encoding:'utf8',maxBuffer:8*1024*1024,input:'stop\n'});
        } finally {
            fs.writeFileSync(file('server.properties'),original);
            if(mutation==='copy') fs.unlinkSync(extra);
            else {
                if(mutation==='damage' && fs.existsSync(target)) {
                    assert.equal(regular(name).toString(),'fixture');
                    fs.unlinkSync(target);
                }
                fs.renameSync(backup,target);
            }
            assert.deepEqual(regular(name),saved);
            assert.deepEqual(regular('server.properties'),original);
            inspect();
        }
        if(result.error)throw result.error;
        assert.equal(result.signal,null);
        const log=result.stdout+'\n'+result.stderr;
        fs.writeFileSync(file('test-results/'+label+'.log'),log,{flag:'wx'});
        assert.ok(log.includes(reason),label+' expected cause');
        assert.ok(log.includes('Required AuthMe plugin or its pinned libraries are missing or invalid'),label+' provider required');
        assert.ok(log.includes('Soil plugin bridge initialization failed'),label+' startup must fail');
        assert.doesNotMatch(log,/Done \(|Soil plugins \d+[.]\d+[.]\d+ [|] enabled=|joined the game/);
        rejected.push(label);
        console.log('PASS',label,'refused before ready, originals restored');
    }
    const {build,inventorySha256}=run;
    fs.writeFileSync(file('test-results/common.json'),JSON.stringify({mode:'authme-negative',build,inventorySha256,rejected},null,2)+'\n',{flag:'wx'});
}

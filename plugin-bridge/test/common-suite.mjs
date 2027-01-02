// Optional full local reproduction. No server starts during --prepare.
// --run accepts only newly prepared fixtures with the user's own EULA settings.
import assert from 'node:assert/strict';
import {spawnSync} from 'node:child_process';
import fs from 'node:fs';
import path from 'node:path';
import {fileURLToPath} from 'node:url';
import {loadTrials,profiles,regression,knownPlatform} from './common-profiles.mjs';

const tests=fileURLToPath(new URL('.',import.meta.url));
const common=[...profiles,'authme-negative',...loadTrials];
const cases=[...common,...new Set(regression.map(([profile])=>profile)),
    'forgeperms-bundle','luckperms-bundle'];
const [action,folder,server,cache,...rest]=process.argv.slice(2);
assert.ok(!rest.length&&folder&&(action==='--prepare'?server:action==='--run'&&!server),
    'Use --prepare <new parent> <Forge> [cache] or --run <parent>');
const parent=path.resolve(folder);
const dir=test=>path.join(parent,'r-'+test);
function run(script,args,strictWarning=false) {
    const result=spawnSync(process.execPath,[path.join(tests,script),...args],{stdio:'inherit',windowsHide:true});
    if(result.error)throw result.error;
    assert.equal(result.signal,null);
    if(strictWarning) {
        assert.equal(result.status,1,'The strict legacy control must report its platform warning');
        const report=JSON.parse(fs.readFileSync(path.join(args[0],'test-results/plugin-first.json'),'utf8'));
        assert.equal(report.code,0);
        assert.equal(report.reason,undefined);
        assert.deepEqual(report.errors,[]);
        assert.deepEqual(report.bad,[knownPlatform]);
        assert.ok(report.mark.includes('WITNESS Essentials running and alias expanded'));
        console.warn('EXPECTED: the strict EssentialsX 2.20.1 control rejected only the original upstream platform warning.');
    } else assert.equal(result.status,0,script+' failed');
}
if(action==='--prepare') {
    assert.ok(!fs.lstatSync(parent,{throwIfNoEntry:false}),'A new parent directory is required');
    fs.mkdirSync(parent,{recursive:true});
    for(const test of cases) {
        run('prepare.mjs',[server,dir(test),test==='authme-negative'?'authme':loadTrials.includes(test)?'full-stack':test,...(cache?[cache]:[])]);
    }
    console.log('Prepared',cases.length,'disposable fixtures. EULA settings are unchanged.');
} else {
    for(const test of cases) {
        const root=dir(test);
        assert.equal(fs.realpathSync(root),root);
        for(const [file,expected] of [['.regionforge-test-only',/^Disposable test server\.[\r\n]*$/],
                ['eula.txt',/^eula=true\s*$/m],['server.properties',/^server-ip=127\.0\.0\.1\r?$/m]]) {
            const p=path.join(root,file);
            assert.ok(fs.lstatSync(p).isFile()&&fs.realpathSync(p)===p);
            assert.match(fs.readFileSync(p,'utf8'),expected,test+' '+file);
        }
        for(const name of ['world','test-results','logs','ops.json','usercache.json'])
            assert.ok(!fs.lstatSync(path.join(root,name),{throwIfNoEntry:false}),'Fresh fixture required: '+test+' '+name);
    }
    for(const test of common)run('common.mjs',[dir(test),test]);
    for(const [fixture,label] of regression) {
        const mode=fixture==='guard'?'luckperms':fixture;
        const phase=['store','restore'].includes(label)?'group-'+label:'normal';
        run('integration.mjs',[dir(fixture),mode,label,phase],fixture==='extras');
    }
    for(const mode of ['forgeperms','luckperms'])run('bundle.mjs',[dir(mode+'-bundle'),mode]);
    console.log('Finished. Use common-report.mjs --inspect <parent> to verify local receipts.');
}

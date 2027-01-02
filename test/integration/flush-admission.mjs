// Use a disposable, marked v2-api fixture. The command writes only to its own test-results subdirectory.
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import {planningFixture} from './inventory-pack.mjs';
import {lab} from './lab.mjs';

const [dir,tag,...extra]=process.argv.slice(2);
assert.ok(dir && /^[a-z0-9-]{1,30}$/.test(tag??'') && !extra.length,
    'node test/integration/flush-admission.mjs <v2-api> <fresh profile>');
const {root,verifyFiles}=planningFixture([dir,tag]);
verifyFiles();
function input(name){
    const file=path.join(root,name),stat=fs.lstatSync(file);
    assert.ok(stat.isFile() && stat.nlink===1 && fs.realpathSync(file)===file,name);
    return file;
}
const original=fs.readFileSync(input('server.properties')),agreement=fs.readFileSync(input('eula.txt'));
let record;
try{
    const {session,save,results}=lab(root,tag,'fixture','flushcheck');
    verifyFiles(results.sha256);
    await session(async({batch})=>{
        const out=await batch('rfprobe flush');
        const prefix=/^\[\d\d:\d\d:\d\d\] \[Server thread\/INFO\] \[STDOUT\/\]: \[dev\.regionforgeprobe\.FlushProbe:run:\d+\]: /;
        assert.deepEqual(out.split(/\r?\n/).map(line=>line.replace(prefix,'')).filter(line=>line.startsWith('RF_FLUSH_CHECK_')),
            ['RF_FLUSH_CHECK_OK rejected=5 written=34 reopened=34']);
        return {rejected:5,written:34,reopened:34};
    });
    verifyFiles();
    record=save;
}finally{
    fs.writeFileSync(input('server.properties'),original);
    assert.deepEqual(fs.readFileSync(input('server.properties')),original);
    assert.deepEqual(fs.readFileSync(input('eula.txt')),agreement);
}
record();

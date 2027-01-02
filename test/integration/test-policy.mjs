// Used by the offline test suite only. Never infer or reset operator lists.
import fs from 'node:fs';
import path from 'node:path';
import assert from 'node:assert/strict';
import crypto from 'node:crypto';

const sha=b=>crypto.createHash('sha256').update(b).digest('hex');
function paths(base) {
    const root=fs.realpathSync(base);
    assert.ok(fs.lstatSync(path.join(root,'.regionforge-test-only')).isFile(),'Unmarked test installation');
    const dir=path.join(root,'config');
    if(fs.existsSync(dir))assert.ok(fs.lstatSync(dir).isDirectory(),'Linked config directory');
    return {root,config:path.join(dir,'regionforge.properties'),journal:path.join(root,'.test-policy.pending.json')};
}
function read(file) {
    const st=fs.lstatSync(file,{throwIfNoEntry:false});
    if(!st)return null;
    assert.ok(st.isFile()&&st.nlink===1,'Not a private fixture file: '+file);
    return fs.readFileSync(file);
}
export function preflight(base) {
    const {root,journal}=paths(base);
    assert.ok(!fs.existsSync(journal),'Unfinished test policy. Stop the lab and run node tools/RestoreTestPolicy.mjs "'+root+'"');
    for(const key of ['banned-ips','banned-players','whitelist','ops','usercache']){
        const data=read(path.join(root,key+'.json'));
        if(data!==null){
            let ok=false;
            try { ok=Array.isArray(JSON.parse(data.toString('utf8'))); } catch {}
            assert.ok(ok,'Invalid '+key+'.json in '+root+'. Restore the stopped fixture from a known good backup.');
        }
    }
}
export function replaceTestPolicy(base,lines) {
    preflight(base);
    const {config,journal}=paths(base),previous=read(config);
    const test=Buffer.from(lines.join('\n')+'\n');
    const record={version:1,previous:previous?.toString('base64')??null,
        original:previous?sha(previous):null,temporary:sha(test)};
    fs.writeFileSync(journal,JSON.stringify(record)+'\n',{flag:'wx',flush:true});
    assert.deepEqual(JSON.parse(read(journal)),record);
    assert.deepEqual(read(config),previous);
    fs.writeFileSync(config,test,{flag:previous?'w':'wx',flush:true});
}
export function restoreTestPolicy(base) {
    const {config,journal}=paths(base);
    const bytes=read(journal);
    assert.ok(bytes,'No pending test policy');
    const record=JSON.parse(bytes);
    assert.equal(record.version,1);
    const previous=record.previous===null?null:Buffer.from(record.previous,'base64');
    assert.equal(previous?sha(previous):null,record.original,'Invalid test policy backup');
    const current=read(config);
    if((current?sha(current):null)!==record.original){
        assert.ok(current && sha(current)===record.temporary,'Configuration changed outside the test. Backup retained.');
        if(previous)fs.writeFileSync(config,previous,{flush:true});
        else fs.unlinkSync(config);
    }
    assert.deepEqual(read(config),previous);
    assert.deepEqual(read(journal),bytes);
    fs.unlinkSync(journal);
}

import assert from 'node:assert/strict';
import {createHash} from 'node:crypto';
import fs from 'node:fs';
import path from 'node:path';
import {checkFixture} from './forge-matrix.mjs';
import {lab,nums} from './lab.mjs';
import {preflight} from './test-policy.mjs';

// Check both worlds and the exact candidate before changing either fixture.
export async function queueLab(prefix,fixture,exercise){
    const [dir,profile,...extra]=process.argv.slice(2);
    const industrial=fixture==='v2-inventory';
    assert.ok(dir&&/^[a-z0-9-]{1,30}$/.test(profile??''));
    assert.deepEqual(extra,industrial?['--industrial']:[]);
    const inventory=industrial?(await import('./inventory-pack.mjs')).planningFixture(process.argv.slice(2)):null;
    const root=fs.realpathSync(dir),file=name=>path.join(root,name),modes=['off','safe'];
    const jars=['regionforge-1.20.1-0.5.9.jar'];
    if(fixture==='v2-api')jars.push('regionforgeprobe.jar');
    const hashes=Object.fromEntries(jars.map(jar=>[jar,createHash('sha256')
        .update(fs.readFileSync(new URL('../../build/'+jar,import.meta.url))).digest('hex')]));
    function check(){
        if(inventory)return inventory.verifyFiles();
        preflight(root);
        assert.deepEqual(checkFixture(root,fixture,...jars),hashes);
    }
    function privateFile(name){
        const p=file(name),stat=fs.lstatSync(p);
        assert.ok(stat.isFile()&&stat.nlink===1&&fs.realpathSync(p)===p,name);
        return p;
    }
    privateFile('.regionforge-test-only');
    check();
    const original=fs.readFileSync(privateFile('server.properties')),agreement=fs.readFileSync(privateFile('eula.txt'));
    assert.match(agreement.toString(),/^eula=true\s*$/mi);
    const existing=name=>fs.lstatSync(file(name),{throwIfNoEntry:false});
    assert.ok(!existing('test-results')||existing('test-results').isDirectory());
    for(const mode of modes){
        const world='rf-'+prefix+'-'+mode+'-'+profile;
        for(const name of [world,'test-results/'+world+'.json','test-results/'+world+'.log','test-results/'+world+'-1.log'])
            assert.ok(!existing(name),'Use a fresh profile: '+name);
    }
    try{
        for(const mode of modes){
            const {session,results,save}=lab(root,profile,mode,prefix+'-'+mode);
            if(inventory)inventory.verifyFiles(results.sha256);
            else assert.deepEqual(results.sha256,hashes);
            const safe=mode==='safe',guard=safe?'off':'disabled';
            function status(out){
                assert.ok(out.includes('RegionForge enabled='+safe+' dimensions='+guard+' regions='+safe+' '));
                assert.ok(out.includes('liveGuard='+guard+' scheduledCallbacks=false '));
                const s=nums(out);
                for(const k of ['errors','clockErrors','decodeErrors','modErrors'])assert.equal(s[k],0,k);
                return s;
            }
            await exercise({root,mode,safe,session,results,status,inventory});
            check();
            save();
        }
    }finally{
        fs.writeFileSync(privateFile('server.properties'),original);
        assert.deepEqual(fs.readFileSync(privateFile('server.properties')),original);
        assert.deepEqual(fs.readFileSync(privateFile('eula.txt')),agreement);
    }
}

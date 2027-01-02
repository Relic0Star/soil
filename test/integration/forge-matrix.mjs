// Optional regression plan. Do not change the release case list or its proofs.
import assert from 'node:assert/strict';
import crypto from 'node:crypto';
import fs from 'node:fs';
import path from 'node:path';
import {cases} from './cases.mjs';

const profiles=new Map([
    ['v2-main','auto'],['v2-probe','probe'],['v2-api','guard'],['v2-immediate','immediate'],
    ['v2-scope','scoped'],['v2-utility','utility'],['v2-strict','utility-strict'],
    ['v2-extra','utility-extra'],['v2-mods','mods'],['v2-create','create']
]);

export function forgeMatrix(prefix) {
    const ids=['auto','mods','create','utility','strict-three','additional','feature-only',
        'live','serial','moving','moving-guard','steps','steps-guard','steps-immediate'];
    const plan=cases(prefix).filter(c=>ids.includes(c.id));
    assert.equal(plan.length,ids.length);
    for(const [fixture,mode] of profiles) {
        const add=(script,name,variant=mode)=>{
            const id=name+'-'+mode, profile=prefix+'-'+id, world='rf-'+name+'-'+profile;
            plan.push({id,fixture,script,mode:variant,args:[profile,variant],world,file:world,audit:null});
        };
        add('compat-report','compatreport',mode==='immediate'?'probe':mode);
        if(['probe','guard','immediate'].includes(mode)) {
            add('climbing','climbing');
            add('handoffs','handoffs');
        }
    }
    return plan;
}

export function expectedMods(fixture) {
    assert.ok(profiles.has(fixture),'Unknown matrix fixture');
    const load=name=>JSON.parse(fs.readFileSync(new URL('./'+name+'.json',import.meta.url),'utf8'));
    if(fixture==='v2-create')return [...load('mods'),...load('create')];
    if(fixture==='v2-mods')return load('mods');
    if(['v2-extra','v2-utility','v2-strict'].includes(fixture)){
        const slugs=['clumps','ferrite-core','modernfix'];
        if(fixture==='v2-extra')slugs.push('jade');
        return load('mods').filter(m=>slugs.includes(m.slug));
    }
    return [];
}

export function checkMods(fixture,installed) {
    const locked=Object.fromEntries(expectedMods(fixture).map(m=>[m.filename,m.sha512]));
    assert.deepEqual(installed,locked,'Expected the exact locked mod set for '+fixture);
}

const hash=(bytes,algorithm='sha256')=>crypto.createHash(algorithm).update(bytes).digest('hex');
const probes=new Set(['v2-api','v2-probe','v2-immediate','v2-scope']);

// Verify third-party JARs independently of the core and probe hashes checked by suite.mjs.
export function checkFixture(dir,fixture,core,probe) {
    assert.equal(fs.readFileSync(path.join(dir,'.regionforge-test-only'),'utf8').trim(),'Disposable test server.');
    const mods=path.join(dir,'mods');
    assert.ok(fs.lstatSync(mods).isDirectory());
    const hasProbe=probes.has(fixture);
    const installed={},inventory={};
    for(const name of fs.readdirSync(mods)) {
        const file=path.join(mods,name);
        assert.ok(fs.lstatSync(file).isFile()&&name.endsWith('.jar'),'Unexpected entry in '+fixture+'/mods');
        const bytes=fs.readFileSync(file);
        inventory[name]=hash(bytes);
        if(name===core||(hasProbe&&name===probe))continue;
        installed[name]=hash(bytes,'sha512');
    }
    checkMods(fixture,installed);
    return inventory;
}

// Derive the machine-readable index from the exact results accepted by the suite.
export function finishMatrix(logs,plan,dirs,digest,probe) {
    const inventories=new Map();
    const coreName='regionforge-1.20.1-0.5.9.jar',probeName='regionforgeprobe.jar';
    const tests=plan.map(test=>{
        const dir=dirs.get(test.fixture);
        if(!inventories.has(test.fixture)) {
            const current=checkFixture(dir,test.fixture,coreName,probeName);
            assert.equal(current[coreName],digest,'Changed core in '+test.fixture);
            if(probes.has(test.fixture))assert.equal(current[probeName],probe,'Changed probe in '+test.fixture);
            inventories.set(test.fixture,current);
        }
        const pass=JSON.parse(fs.readFileSync(path.join(logs,test.id+'.pass.json'),'utf8'));
        const bytes=fs.readFileSync(path.join(dir,'test-results',test.file+'.json'));
        assert.deepEqual(pass.test,test);
        assert.equal(pass.digest,digest);
        assert.equal(pass.probe,probe);
        assert.equal(pass.summary,hash(bytes));
        const result=JSON.parse(bytes);
        assert.deepEqual(result.sha256,inventories.get(test.fixture),'Changed JAR inventory for '+test.id);
        assert.equal(result.world,test.world);
        assert.equal(result.mode,test.mode);
        assert.ok(Array.isArray(result.runs)&&result.runs.length>0);
        const entry={id:test.id,fixture:test.fixture,world:test.world,mode:test.mode,boots:result.runs.length,
            sha256:result.sha256,summarySha256:pass.summary};
        if(test.audit) {
            const data=fs.readFileSync(path.join(dir,'test-results',test.world+'-anvil.json'));
            const audit=JSON.parse(data);
            assert.equal(audit.world,test.world,'Wrong audit world for '+test.id);
            assert.equal(audit.mode,test.audit,'Wrong audit mode for '+test.id);
            assert.equal(audit.passed,true,'Missing audit pass for '+test.id);
            entry.auditSha256=hash(data);
        }
        return entry;
    });
    const matrix={schema:1,coreSha256:digest,probeSha256:probe,boots:tests.reduce((n,t)=>n+t.boots,0),tests};
    const file=path.join(logs,'forge-matrix.json');
    if(fs.existsSync(file))assert.deepEqual(JSON.parse(fs.readFileSync(file,'utf8')),matrix);
    else fs.writeFileSync(file,JSON.stringify(matrix,null,2)+'\n',{flag:'wx'});
    console.log('PASS Forge matrix',tests.length,'cases',matrix.boots,'boots');
}

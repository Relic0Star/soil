// A marked v2-api fixture only. No changes to the release matrix, EULA or installed JARs.
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import {lab,nums} from './lab.mjs';
import {preflight,replaceTestPolicy,restoreTestPolicy} from './test-policy.mjs';

const [dir,profile,mode,...extra]=process.argv.slice(2);
assert.ok(dir&&profile&&!extra.length&&['strict','machines','furnaces'].includes(mode),
    'node test/integration/forge-recipes.mjs <v2-api> <new profile> strict|machines|furnaces');
assert.match(profile,/^[a-z0-9-]{1,30}$/);
const root=path.resolve(dir),file=name=>path.join(root,name);
assert.equal(fs.realpathSync(root),root);
preflight(root);
assert.equal(fs.readFileSync(file('.regionforge-test-only'),'utf8').trim(),'Disposable test server.');
assert.match(fs.readFileSync(file('eula.txt'),'utf8'),/^eula=true\s*$/mi);
const jars=['regionforge-1.20.1-0.5.9.jar','regionforgeprobe.jar'];
assert.ok(fs.lstatSync(file('mods')).isDirectory());
assert.deepEqual(fs.readdirSync(file('mods')).sort(),jars);
for(const name of jars){
    const jar=file('mods/'+name);
    assert.ok(fs.lstatSync(jar).isFile());
    assert.ok(fs.readFileSync(jar).equals(fs.readFileSync(new URL('../../build/'+name,import.meta.url))),name);
}

const lines=['workers=4','min-machines=8'];
if(mode!=='strict')lines.push('reviewed-mods.machines=regionforgeprobe');
if(mode==='furnaces')lines.push('reviewed-mods.furnaces=regionforgeprobe');
const config=file('config/regionforge.properties');
const original=fs.existsSync(config)?fs.readFileSync(config):null;
const cells=[-384,384].flatMap(x=>[-384,384].map(z=>[x,z]));
const query=['rfrecipe report','regionforge status'];
const measure=out=>{
    const line=out.split(/\r?\n/).find(l=>l.startsWith('RF_RECIPE_RESULT '));
    assert.ok(line,'No recipe measurements');
    const r=nums(line),stats=nums(out);
    assert.equal(r.ovens,32);
    assert.equal(r.invalid,0);
    assert.equal(stats.errors,0);
    assert.equal(stats.clockErrors,0);
    return {...r,joinedMachineTicks:stats.joinedMachineTicks,cookSteps:stats.cookSteps,
        cookInvalidations:stats.cookInvalidations};
};
replaceTestPolicy(root,lines);
try{
    const {session,save}=lab(root,profile,mode,'recipes');
    await session(async({batch,until})=>{
        const run=async op=>assert.ok((await batch('rfrecipe '+op)).includes('RF_RECIPE_OK '+op),op);
        const status=await batch('regionforge status');
        assert.match(status,/\bmachines=false\b/);
        const report=await batch('regionforge compat report');
        const machine=report.split(/\r?\n/).find(l=>l.includes('"type":"compat_feature","feature":"machines"'));
        assert.ok(machine?.includes('"reviewClear":'+(mode!=='strict'))&&machine.includes('"forge-ticker-owner"'));
        assert.ok(status.includes('furnacePolicy='+(mode==='furnaces')));
        await batch(cells.map(([x,z])=>'forceload add '+x+' '+z));
        await until(cells.map(([x,z],i)=>'execute if loaded '+x+' 80 '+z+' run say RF_RECIPE_READY_'+i),
            out=>(out.match(/RF_RECIPE_READY_\d/g)||[]).length===4);
        await run('build');
        try{
            await until(query,out=>measure(out).minProgress>=4);
            await run('arm');
            const custom=measure(await until(query,out=>measure(out).measuredTicks>=10));
            console.log('CUSTOM',mode,JSON.stringify(custom));
            await run('wrap');
            const wrapped=measure(await until(query,out=>measure(out).minProgress>custom.maxProgress+5));
            console.log('WRAPPED',mode,JSON.stringify(wrapped));
            await run('plain');
            const plain=measure(await until(query,out=>{
                const r=measure(out);
                return r.minProgress>wrapped.maxProgress+4&&(mode!=='furnaces'||r.cookSteps>=64);
            },12000));
            console.log('PLAIN',mode,JSON.stringify(plain));
            await run('empty');
            const empty=measure(await until(query,out=>measure(out).firstProgress>=0));
            console.log('EMPTY',mode,JSON.stringify(empty));
            await run('plain');
            const restored=measure(await until(query,out=>{
                const r=measure(out);
                return r.minProgress>=6&&(mode!=='furnaces'||r.cookSteps>=empty.cookSteps+64);
            },12000));
            await run('remove');
            // Capture the very first completed world tick after the in-place change.
            const removed=measure(await until(query,out=>measure(out).firstProgress>=0));
            console.log('REMOVED',mode,JSON.stringify(removed));
            for(const r of [custom,wrapped]){
                assert.equal(r.wrongMatches,0,'recipe.matches left the level owner');
                assert.equal(r.wrongAssemblies,0,'recipe.assemble left the level owner');
                assert.equal(r.assemblies,r.ovens*r.measuredTicks,'expected one assembly per active tick');
                assert.equal(r.matches,r.assemblies,'duplicate or skipped recipe lookup');
                assert.equal(r.cookSteps,0,'custom recipe entered a detached cooking window');
                assert.equal(r.joinedMachineTicks,0,'modded furnace ticker entered a live batch');
            }
            assert.ok(wrapped.assemblies>custom.assemblies);
            assert.equal(empty.firstProgress,0,'stale cooking window after in-place mutation of the recipe result');
            assert.equal(empty.maxProgress,0);
            assert.equal(removed.firstProgress,0,'stale cooking window after RecipeManager.replaceRecipes');
            assert.equal(removed.maxProgress,0);
            if(mode==='furnaces'){
                assert.ok(plain.cookSteps>=64);
                assert.ok(empty.cookInvalidations>plain.cookInvalidations);
                assert.ok(removed.cookInvalidations>restored.cookInvalidations);
            }else assert.equal(plain.cookSteps,0);
            return {custom,wrapped,plain,empty,restored,removed};
        }finally{await run('restore');}
    });
    save();
}finally{
    restoreTestPolicy(root);
    assert.deepEqual(fs.existsSync(config)?fs.readFileSync(config):null,original);
}

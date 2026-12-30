// Compile only the test. Runtime classpath deliberately excludes Forge and Minecraft.
import assert from 'node:assert/strict';
import {spawnSync} from 'node:child_process';
import {createHash} from 'node:crypto';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import {fileURLToPath} from 'node:url';

const here=path.dirname(fileURLToPath(import.meta.url)),repo=path.resolve(here,'../..');
const [base,artifact=path.join(repo,'build/classes')]=process.argv.slice(2);
if(!base||process.argv.length>4)throw Error('node test/mixin-policy/check.mjs <Forge install> [classes directory or dev JAR]');
const lock=fs.readFileSync(path.join(repo,'tools/installer/runtime.tsv'),'utf8').trim().split(/\r?\n/);
const libraries=lock.filter(row=>!row.startsWith('#')).map(row=>row.split('\t')).filter(([, ,name])=>
    /^org\/ow2\/asm\/(?:asm|asm-tree)\/9\.9\.1\//.test(name)||/^org\/spongepowered\/mixin\/0\.8\.5\//.test(name));
assert.equal(libraries.length,3);
const deps=libraries.map(([sha,size,name])=>{
    const file=path.join(base,'libraries',name),bytes=fs.readFileSync(file);
    assert.equal(bytes.length,Number(size),name);
    assert.equal(createHash('sha256').update(bytes).digest('hex'),sha,name);
    return path.resolve(file);
});
const cp=[fs.realpathSync(artifact),...deps].join(path.delimiter);
const tmp=fs.realpathSync(os.tmpdir()), out=fs.mkdtempSync(path.join(tmp,'soil-mixin-policy-'));
function run(name,args){
    const bin=process.env.JAVA_HOME?path.join(process.env.JAVA_HOME,'bin',name+(process.platform==='win32'?'.exe':'')):name;
    const result=spawnSync(bin,args,{cwd:out,encoding:'utf8',windowsHide:true});
    if(result.error)throw result.error;
    // Negative cases each emit a normal fallback notice from the real policy.
    for(const line of result.stdout.split(/\r?\n/))if(line&&!line.startsWith('[RegionForge] '))console.log(line);
    if(result.stderr)process.stderr.write(result.stderr);
    assert.equal(result.status,0,name+' failed');
}
try{
    run('javac',['--release','17','-proc:none','-encoding','UTF-8','-classpath',cp,'-d',out,path.join(here,'PolicyCheck.java')]);
    run('java',['-Dregionforge.bypass=true','-cp',out+path.delimiter+cp,'PolicyCheck']);
}finally{
    assert.equal(path.dirname(fs.realpathSync(out)),tmp);
    fs.rmSync(out,{recursive:true,force:true});
}

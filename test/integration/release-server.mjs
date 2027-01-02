// Exercise the public ZIP itself. Only the operator can accept the EULA between phases.
import assert from 'node:assert/strict';
import {spawnSync} from 'node:child_process';
import {createHash} from 'node:crypto';
import fs from 'node:fs';
import path from 'node:path';
import {fileURLToPath} from 'node:url';
import {crc32,inflateRawSync} from 'node:zlib';
import {preflight} from './test-policy.mjs';

const root=fileURLToPath(new URL('../../',import.meta.url)),win=process.platform==='win32';
const home=process.env.JAVA17_HOME||process.env.JAVA_HOME;
const java=home?path.resolve(home,'bin',win?'java.exe':'java'):'java';
const env={...process.env,REGIONFORGE_NOPAUSE:'1'};
// launch.mjs deliberately clears JAVA_HOME on Windows to exercise launcher discovery.
if(win&&home){
    const key=Object.keys(env).find(k=>k.toLowerCase()==='path')||'Path';
    env[key]=path.dirname(java)+path.delimiter+(env[key]||'');
}
const folder='Soil-1.20.1',zipName=folder+'-0.5.9-server.zip',core='regionforge-1.20.1-0.5.9.jar';
const marker='.regionforge-test-only',marked='Disposable test server.\n',receipt='release-test.json';
const sha=b=>createHash('sha256').update(b).digest('hex');
const missing=p=>!fs.lstatSync(p,{throwIfNoEntry:false});
function directory(p){
    assert.ok(fs.lstatSync(p).isDirectory()&&fs.realpathSync(p)===p,'Expected unlinked directory '+p);
}
function regular(p){
    const st=fs.lstatSync(p);
    assert.ok(st.isFile()&&st.nlink===1&&fs.realpathSync(p)===p,'Expected unlinked file '+p);
    return fs.readFileSync(p);
}
function only(p,names){
    directory(p);
    assert.deepEqual(fs.readdirSync(p).sort(),[...names].sort(),'Unexpected contents of '+p);
}
function run(command,args,cwd,code=0){
    const result=spawnSync(command,args,{cwd,env,windowsHide:true,encoding:'utf8',maxBuffer:32*1024*1024});
    if(result.error)throw result.error;
    const log=result.stdout+'\n'+result.stderr;
    assert.equal(result.signal,null);
    assert.equal(result.status,code,command+' '+args[0]+' failed\n'+log.slice(-2500));
    return log;
}
function checkedArchive(release){
    only(release,[zipName]);
    const log=run(java,['-Dfile.encoding=UTF-8','tools/CheckServer.java',release],root);
    const bytes=regular(path.join(release,zipName));
    assert.ok(log.includes('PASS one server ZIP')&&log.includes(sha(bytes)+'  '+zipName),'ZIP changed during review');
    return bytes;
}

// Read only the short, single-disk, DEFLATE format written by Release.java.
// Recompute every member directly from the checked ZIP again on --run, so
// editing a local receipt cannot authorize a different launcher or JAR.
function members(zip){
    const end=zip.length-22,prefix=folder+'/';
    assert.equal(zip.readUInt32LE(end),0x06054b50);
    const count=zip.readUInt16LE(end+10),files=new Map();
    let pos=zip.readUInt32LE(end+16);
    assert.equal(pos+zip.readUInt32LE(end+12),end);
    for(let i=0;i<count;i++){
        assert.equal(zip.readUInt32LE(pos),0x02014b50);
        const start=zip.readUInt32LE(pos+42),length=zip.readUInt16LE(pos+28);
        const name=zip.subarray(pos+46,pos+46+length).toString('utf8');
        assert.ok(name.startsWith(prefix)&&zip.readUInt16LE(pos+10)===8);
        const key=name.slice(prefix.length);
        assert.ok(!files.has(key)&&!/[\\:\0]/.test(key));
        assert.ok(key==='plugins/'||key.split('/').every(s=>s&&s!=='.'&&s!=='..'),'Invalid ZIP path');
        assert.equal(zip.readUInt32LE(start),0x04034b50);
        assert.equal(zip.readUInt16LE(start+26),length);
        assert.equal(zip.subarray(start+30,start+30+length).toString('utf8'),name);
        const from=start+30+length+zip.readUInt16LE(start+28);
        const bytes=inflateRawSync(zip.subarray(from,from+zip.readUInt32LE(pos+20)),{maxOutputLength:16_000_000});
        assert.equal(bytes.length,zip.readUInt32LE(pos+24));
        assert.equal(crc32(bytes),zip.readUInt32LE(pos+16));
        files.set(key,bytes);
        pos+=46+length+zip.readUInt16LE(pos+30)+zip.readUInt16LE(pos+32);
    }
    assert.equal(pos,end);
    assert.equal(files.get('plugins/')?.length,0);
    return files;
}

function launcher(bypass){return win?(bypass?'start-forge-only.bat':'start.bat'):'start.sh'}
function start(server,option,expected=0){
    const bypass=option==='--forge-only',script=launcher(bypass);
    const args=win?['/d','/c',script]:[script];
    if(option&&!(win&&bypass))args.push(option);
    return run(win?'cmd.exe':'sh',args,server,expected);
}
function inactive(log){
    assert.match(log,/Verified 96 Forge installation JARs \(SHA-256\)/);
    assert.match(log,/\[Soil\] Bridge inactive\./);
    assert.doesNotMatch(log,/Enabled bridge for|Soil plugins [\d.]+ \| enabled=|Soil plugin runtime closed/);
}
function checkReport(server,profile,bypass,hashes){
    const world='rf-survival-'+profile,base=path.join(server,'test-results',world);
    const {sessions,...report}=JSON.parse(regular(base+'.json'));
    assert.deepEqual(report,{profile,bypass,launcher:launcher(bypass),onlineMode:true,host:'127.0.0.1',gameMode:'survival',
        normalTerrain:true,mods:[core],sha256:hashes['mods/'+core],setupSha256:hashes['regionforge-setup.jar'],passed:true});
    assert.deepEqual(sessions.map(s=>s.restart),[false,true]);
    for(const s of sessions){
        assert.ok(s.stopped&&s.netherPortal&&s.barrel&&s.startMs>0&&s.observedSeed==='1406192349619299901');
        if(bypass)assert.deepEqual([s.portals,s.worldPeak,s.worldBatches],[0,0,0]);
        else assert.ok(s.worldPeak>=2&&s.worldBatches>1&&(s.restart||s.portals>=1));
        const log=regular(base+(s.restart?'-restart':'')+'.log').toString();
        inactive(log);
        assert.ok(log.includes('>>> stop')&&log.includes('All dimensions are saved'));
    }
    assert.ok(regular(path.join(server,world,'level.dat')).length>0);
}

function main(args){
    const [action,source,dest]=args,prepare=action==='--prepare';
    assert.ok(args.length===3&&(prepare||action==='--run')&&[source,dest].every(p=>p.trim()&&!p.split(/[\\/]/).includes('..')),
        'node test/integration/release-server.mjs --prepare|--run <release directory> <test parent>');
    const release=path.resolve(source),parent=path.resolve(dest),server=path.join(parent,folder);
    assert.ok(parent!==release&&!parent.startsWith(release+path.sep)&&!release.startsWith(parent+path.sep));
    directory(path.dirname(parent));
    if(prepare)assert.ok(missing(parent),'Use a new, nonexistent test directory');
    else only(parent,[folder,receipt]);
    assert.match(run(java,['-version'],root),/version "17(?:[."])/);
    const zip=checkedArchive(release),files=members(zip);
    const hashes=Object.fromEntries([...files].map(([k,b])=>[k,sha(b)]));
    const proof={archive:zipName,zipSha256:sha(zip),pathsSha256:sha(JSON.stringify([release,parent])),sha256:hashes};
    const record=path.join(parent,receipt),file=k=>path.join(server,k);
    function inspect(accepted,pristine){
        directory(server);
        const paths=new Set([marker]);
        assert.equal(regular(file(marker)).toString(),marked);
        for(const [key,digest] of Object.entries(hashes)){
            for(let p=key.replace(/\/$/,'');p!=='.';p=path.posix.dirname(p))paths.add(p);
            if(key==='plugins/')continue;
            const bytes=regular(file(key));
            if(accepted&&key==='eula.txt'){
                const active=bytes.toString().split(/\r?\n/).map(s=>s.trim()).filter(s=>s&&!/^[#!]/.test(s));
                assert.deepEqual(active,['eula=true'],'Only the operator may accept the EULA in this test copy');
            }else assert.equal(sha(bytes),digest,'Modified release file '+key);
        }
        only(file('mods'),[core]);
        only(file('plugins'),[]);
        only(file('soil-libs'),['bridge','soil-runtime-1.20.1-0.1.5.jar']);
        only(file('soil-libs/bridge'),['soil-plugins-1.20.1-0.1.5.jar']);
        assert.ok(missing(file('world')),'Unexpected default world');
        if(pristine){
            function walk(dir){
                for(const entry of fs.readdirSync(file(dir),{withFileTypes:true})){
                    const name=dir+entry.name;
                    assert.ok(paths.delete(name)&&!entry.isSymbolicLink(),'Unexpected or linked test entry '+name);
                    if(entry.isDirectory())walk(name+'/');
                }
            }
            walk('');
            assert.equal(paths.size,0,'Expected a fresh, uninstalled test copy');
        }
    }
    if(prepare){
        fs.mkdirSync(parent);
        fs.mkdirSync(server);
        for(const [key,data] of files){
            const out=file(key);
            assert.ok(out.startsWith(server+path.sep));
            if(key==='plugins/')fs.mkdirSync(out);
            else{
                fs.mkdirSync(path.dirname(out),{recursive:true});
                directory(path.dirname(out));
                fs.writeFileSync(out,data,{flag:'wx'});
            }
        }
        assert.match(regular(file('eula.txt')).toString(),/^eula=false\r?$/m);
        fs.writeFileSync(file(marker),marked,{flag:'wx'});
        inspect(false,true);
        for(const option of ['', '--forge-only']){
            const log=start(server,option,3);
            assert.match(log,/aka\.ms\/MinecraftEULA/);
            assert.doesNotMatch(log,/Installing Forge|Done \(/);
            inspect(false,true);
        }
        fs.writeFileSync(record,JSON.stringify(proof,null,2)+'\n',{flag:'wx'});
        console.log('PASS release ZIP and both EULA refusals, no install or world. Operator review required in '+file('eula.txt'));
        return;
    }
    assert.deepEqual(JSON.parse(regular(record)),proof,'Release ZIP, source or test directory changed');
    inspect(true,true);
    preflight(server);
    for(const option of ['--install','--verify']){
        inactive(start(server,option));
        inspect(true,false);
        console.log('PASS '+option+', 96 Forge JARs, bridge inactive');
    }
    for(const [profile,bypass] of [['release059',false],['bypass059',true]]){
        assert.ok(missing(file('rf-survival-'+profile)));
        preflight(server);
        run(process.execPath,['test/integration/launch.mjs',server,profile,...(bypass?['--forge-only']:[])],root);
        checkReport(server,profile,bypass,hashes);
        inspect(true,false);
        console.log('PASS '+profile+' first start, save, clean stop and restart');
    }
    inactive(start(server,'--verify'));
    inspect(true,false);
    assert.equal(sha(checkedArchive(release)),proof.zipSha256);
    console.log('PASS unchanged public ZIP, four sessions, only the core mod and no plugins');
}
main(process.argv.slice(2));

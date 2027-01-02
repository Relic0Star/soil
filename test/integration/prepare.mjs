// Create a separate, non-running test installation from verified Forge libs.
// This creates eula=false. Never copy a production world or its EULA setting.
import fs from 'node:fs';
import path from 'node:path';
import crypto from 'node:crypto';
import {fileURLToPath} from 'node:url';
import {spawnSync,execFile} from 'node:child_process';
import {promisify} from 'node:util';
import {setTimeout as delay} from 'node:timers/promises';
import assert from 'node:assert/strict';

const [baseArg,output,kind='auto']=process.argv.slice(2);
if(!output||!['baseline','auto','mods','trusted','api','probe','create','create-trusted','utility','utility-strict','utility-extra','scoped','noentity','nosections','packets','packet-guard','stock-packets','noblock','machine-create','nopages','pagefifo','pagebig','noview','immediate','nospawn','nocap','capsserial','notables','nowalk','nofluid','nosupport','nodelta','noborder','nosweep','nodry','nocount','noheights','noprepare','directread','native-storage','uniform-only','mixed-only'].includes(kind))throw Error(
    'node test/integration/prepare.mjs <Forge install> <new test folder> baseline|auto|mods|trusted|api|probe|create|create-trusted|utility|utility-strict|utility-extra|scoped|noentity|nosections|packets|packet-guard|stock-packets|noblock|machine-create|nopages|pagefifo|pagebig|noview|immediate|nospawn|nocap|capsserial|notables|nowalk|nofluid|nosupport|nodelta|noborder|nosweep|nodry|nocount|noheights|noprepare|directread|native-storage|uniform-only|mixed-only');
const dir=path.dirname(fileURLToPath(import.meta.url)),root=path.resolve(dir,'../..');
const base=fs.realpathSync(baseArg), target=path.resolve(output), file=name=>path.join(target,name);
if(fs.existsSync(target)||target.startsWith(path.join(base,'libraries')+path.sep))throw Error('Use a new test folder outside libraries');
const mod='regionforge-1.20.1-0.5.9.jar', setup='regionforge-setup.jar';
const java=process.env.JAVA_HOME?path.join(process.env.JAVA_HOME,'bin',process.platform==='win32'?'java.exe':'java'):'java';
const verify=spawnSync(java,['-jar',path.join(root,'build',setup),'--verify'],{cwd:base,stdio:'inherit',windowsHide:true});
assert.equal(verify.status,0,'Build the setup utility and provide a clean, verified Forge installation');
fs.cpSync(path.join(root,'server'),target,{recursive:true,errorOnExist:true,force:false});
fs.mkdirSync(file('mods'));
fs.mkdirSync(file('config'));
fs.writeFileSync(file('.regionforge-test-only'),'Disposable test server.\n',{flag:'wx'});
fs.copyFileSync(path.join(root,'build',setup),file(setup));
const lock=fs.readFileSync(path.join(root,'tools/installer/runtime.tsv'),'utf8').trim().split(/\r?\n/);
const libs=lock.filter(l=>!l.startsWith('#')).map(l=>l.split('\t')[2]);
for(const name of ['win_args.txt','unix_args.txt'])libs.push('net/minecraftforge/forge/1.20.1-47.4.32/'+name);
for(const relative of libs){
    const dst=file('libraries/'+relative);
    fs.mkdirSync(path.dirname(dst),{recursive:true});
    fs.copyFileSync(path.join(base,'libraries',relative),dst);
}
if(kind!=='baseline')fs.copyFileSync(path.join(root,'build',mod),file('mods/'+mod));
if(['packets','packet-guard'].includes(kind))fs.writeFileSync(file('config/regionforge.properties'),'workers=4\nfast-packet-compression=true\n');
if(['api','probe','scoped','noentity','noblock','machine-create','packet-guard','immediate'].includes(kind))fs.copyFileSync(path.join(root,'build/regionforgeprobe.jar'),file('mods/regionforgeprobe.jar'));
if(kind==='stock-packets')fs.writeFileSync(file('config/regionforge.properties'),'workers=4\ncenter-first-transfers=false\n');
if(kind==='immediate')fs.writeFileSync(file('config/regionforge.properties'),'trusted-mods=regionforgeprobe\nworkers=4\nmin-entities=4\nowner-batching=false\n');
if(kind==='noprepare')fs.writeFileSync(file('config/regionforge.properties'),'workers=4\nprepare-section-counts=false\n');
if(kind==='uniform-only'||kind==='mixed-only')fs.writeFileSync(file('config/regionforge.properties'),
    'workers=4\nuniform-section-writes='+(kind==='uniform-only')+'\nmixed-section-writes='+(kind==='mixed-only')+'\n');
if(kind==='native-storage')fs.writeFileSync(file('config/regionforge.properties'),
    'workers=4\narrival-holds=false\nuniform-section-writes=false\nmixed-section-writes=false\nparallel-region-flush=false\npaced-autosave=false\nrandom-tick-index=false\n');
if(kind==='directread')fs.writeFileSync(file('config/regionforge.properties'),'workers=4\nparallel-chunk-reads=false\n');
if(kind==='noheights')fs.writeFileSync(file('config/regionforge.properties'),'workers=4\nskip-stored-heightmaps=false\n');
if(kind==='nocount')fs.writeFileSync(file('config/regionforge.properties'),'workers=4\nsection-palette-counts=false\n');
if(kind==='nodry')fs.writeFileSync(file('config/regionforge.properties'),'workers=4\ndry-section-filter=false\n');
if(kind==='noborder')fs.writeFileSync(file('config/regionforge.properties'),'workers=4\nchunk-border-search=false\n');
if(kind==='nosweep')fs.writeFileSync(file('config/regionforge.properties'),'workers=4\nmovement-block-search=false\n');
if(kind==='nodelta')fs.writeFileSync(file('config/regionforge.properties'),'workers=4\nchunk-watch-delta=false\n');
if(kind==='nosupport')fs.writeFileSync(file('config/regionforge.properties'),'workers=4\nsupporting-block-search=false\n');
if(kind==='nofluid')fs.writeFileSync(file('config/regionforge.properties'),'workers=4\nempty-fluid-finish=false\n');
if(kind==='nowalk')fs.writeFileSync(file('config/regionforge.properties'),'workers=4\nwalk-neighbour-filter=false\n');
if(kind==='notables')fs.writeFileSync(file('config/regionforge.properties'),'workers=4\nreuse-spawn-tables=false\n');
if(kind==='capsserial')fs.writeFileSync(file('config/regionforge.properties'),'workers=4\nparallel-dimensions=off\n');
if(kind==='nocap')fs.writeFileSync(file('config/regionforge.properties'),'workers=4\nlocal-mob-cap-scan=false\n');
if(kind==='nospawn')fs.writeFileSync(file('config/regionforge.properties'),'workers=4\nspawn-player-filter=false\n');
if(kind==='noview')fs.writeFileSync(file('config/regionforge.properties'),'workers=4\ntracking-window=false\n');
if(kind==='pagebig')fs.writeFileSync(file('config/regionforge.properties'),'workers=4\nexpanded-block-cache=true\n');
if(kind==='pagefifo')fs.writeFileSync(file('config/regionforge.properties'),'workers=4\nprotect-hot-pages=false\n');
if(kind==='nopages')fs.writeFileSync(file('config/regionforge.properties'),'workers=4\nblock-page-cache=false\n');
if(kind==='noblock')fs.writeFileSync(file('config/regionforge.properties'),'workers=4\nblock-entity-clocks=false\n');
if(kind==='machine-create')fs.writeFileSync(file('config/regionforge.properties'),'workers=4\ntrusted-mods=\ncompatibility-profile=strict\n');
if(kind==='nosections')fs.writeFileSync(file('config/regionforge.properties'),'workers=4\nsmall-section-queries=false\n');
if(kind==='noentity')fs.writeFileSync(file('config/regionforge.properties'),'workers=4\nentity-clocks=false\n');
if(kind==='scoped')fs.writeFileSync(file('config/regionforge.properties'),'workers=4\ntrusted-mods=\nreviewed-mods.campfires=regionforgeprobe\n');
if(kind==='probe')fs.writeFileSync(file('config/regionforge.properties'),'trusted-mods=regionforgeprobe\nworkers=4\nmin-entities=4\n');
if(['mods','trusted','create','create-trusted','machine-create'].includes(kind)||kind.startsWith('utility')){
    let mods=JSON.parse(fs.readFileSync(path.join(dir,'mods.json'),'utf8'));
    if(kind.startsWith('utility')){
        const keep=['clumps','ferrite-core','modernfix'];
        if(kind==='utility-extra')keep.push('jade');
        mods=mods.filter(m=>keep.includes(m.slug));
        assert.equal(mods.length,keep.length);
        const preset=kind==='utility-strict'?'strict':'utility';
        fs.writeFileSync(file('config/regionforge.properties'),'workers=4\ntrusted-mods=\ncompatibility-profile='+preset+'\n');
    }
    if(kind.startsWith('create')||kind==='machine-create')mods.push(...JSON.parse(fs.readFileSync(path.join(dir,'create.json'),'utf8')));
    const cache=path.join(root,'.work','mod-cache');
    fs.mkdirSync(cache,{recursive:true});
    const valid=(b,rec)=>b.length===rec.size&&crypto.createHash('sha512').update(b).digest('hex')===rec.sha512;
    async function get(rec){
        const url=new URL(rec.url);
        assert.equal(url.origin,'https://cdn.modrinth.com');
        assert.equal(path.basename(rec.filename),rec.filename);
        const cached=path.join(cache,rec.filename);
        if(fs.existsSync(cached)&&valid(fs.readFileSync(cached),rec))return cached;
        for(let i=0;i<2;i++){
            try{
                const res=await fetch(url,{signal:AbortSignal.timeout(20000),headers:{'User-Agent':'RegionForge-test/0.1'}});
                if(!res.ok)throw Error('HTTP '+res.status);
                const data=Buffer.from(await res.arrayBuffer());
                assert.ok(valid(data,rec),'Mod digest mismatch');
                fs.writeFileSync(cached,data);
                return cached;
            }catch(e){await delay((i+1)*500)}
        }
        // Some networks reset long CDN connections. Fall back to short ranges,
        // then check the complete SHA-512 before placing anything in mods/.
        const chunk=128*1024, pieces=[];
        let next=0;
        const run=promisify(execFile);
        await Promise.all(Array.from({length:4},async()=>{
            while(next<rec.size){
                const start=next,end=Math.min(rec.size,start+chunk)-1;
                next+=chunk;
                for(let retry=0;retry<8;retry++){
                    try{
                        const {stdout}=await run(process.platform==='win32'?'curl.exe':'curl',
                            ['-fsSL','--connect-timeout','8','--max-time','18','--range',start+'-'+end,rec.url],
                            {windowsHide:true,encoding:'buffer',maxBuffer:chunk*2});
                        assert.equal(stdout.length,end-start+1);
                        pieces[start/chunk]=stdout;
                        break;
                    }catch(e){if(retry===7)throw e;await delay(300*(retry+1))}
                }
            }
        }));
        const data=Buffer.concat(pieces);
        assert.ok(valid(data,rec),'Mod digest mismatch');
        fs.writeFileSync(cached,data);
        return cached;
    }
    for(const entry of mods){
        console.log('Checking',entry.slug,entry.version);
        fs.copyFileSync(await get(entry),file('mods/'+entry.filename));
    }
    // An explicit test variant, never a default for a production modpack.
    if(kind==='trusted'||kind==='create-trusted'){
        const ids='balm,clumps,farmersdelight,ferritecore,jade,kuma_api,mixinextras,modernfix,waystones';
        fs.writeFileSync(file('config/regionforge.properties'),'trusted-mods='+ids+
            (kind==='create-trusted'?',create,flywheel,ponder':'')+'\n');
    }
}
console.log('Created',target,'with eula=false. Read the Minecraft EULA before starting this fixture.');

// Creates a new, loopback-only test installation. Never sets eula=true.
import fs from 'node:fs';
import path from 'node:path';
import {fileURLToPath} from 'node:url';
import {spawnSync} from 'node:child_process';
import crypto from 'node:crypto';
import assert from 'node:assert/strict';
import {profiles,guarded,withLibrary,selectedPlugins,authConfig,authOnly,legacyAuth} from './common-profiles.mjs';

const [base,output,profile='bridge',cachePath]=process.argv.slice(2);
const common=profiles.includes(profile)||authOnly(profile);
if (authOnly(profile)) assert.ok(cachePath,'A verified local AuthMe cache is required');
const auth=guarded(profile),cmi=withLibrary(profile);
const bundle=['forgeperms-bundle','luckperms-bundle'].includes(profile);
const quietFarm=['forgeperms-farm-stop','luckperms-farm-stop'].includes(profile);
const where=bundle||quietFarm||['forgeperms-where','luckperms-where'].includes(profile);
const display=bundle||['forgeperms-display','luckperms-display'].includes(profile);
const quiet=bundle||quietFarm||profile==='forgeperms-stop';
const mode=where||display||quiet?profile.split('-')[0]:profile;
assert.ok(base&&output&&(common||['bridge','default','external','regional','common','luckperms','forgeperms','worldedit','extras','guard','mixed'].includes(mode)),
    'node plugin-bridge/test/prepare.mjs <Forge> <new folder> <profile> [plugin jar cache]');
const root=fileURLToPath(new URL('../../',import.meta.url));
const moduleRoot=path.join(root,'plugin-bridge');
const artifacts=path.join(moduleRoot,'build');
const test=path.resolve(output);
assert.ok(!fs.existsSync(test),'New directory required');
const guardedMods=mode==='guard'||mode==='full-utility';
const modeMods=mode==='mixed'?'create':guardedMods?'utility-extra':'auto';
const cache=cachePath?fs.realpathSync(cachePath):null;
const manifest=JSON.parse(fs.readFileSync(new URL('plugins.json',import.meta.url),'utf8'));
function run(cmd,args) {
    const r=spawnSync(cmd,args,{cwd:root,stdio:'inherit',windowsHide:true});
    if (r.error) throw r.error;
    assert.equal(r.status,0,cmd+' failed');
}
function pluginFile({name,type}) {
    if (bundle&&!/^(LuckPerms-|PlaceholderAPI-)/.test(name)) return false;
    if (type==='forge') return mode==='forgeperms';
    if (/^worldedit-bukkit-/.test(name)) return ['worldedit','extras','mixed'].includes(mode);
    if (/^EssentialsX-/.test(name)) return mode==='extras';
    if (/^LuckPerms-/.test(name)) return ['guard','luckperms','mixed'].includes(mode);
    return ['common','guard','luckperms','forgeperms','mixed'].includes(mode);
}
const selections=common?selectedPlugins(profile):manifest.filter(pluginFile);
function verify(filename,expected) {
    assert.ok(fs.lstatSync(filename).isFile());
    const sha=crypto.createHash('sha256').update(fs.readFileSync(filename)).digest('hex');
    assert.equal(sha,expected,'Test plugin checksum mismatch: '+path.basename(filename));
}
const selected=[];
for(const e of selections) {
    assert.match(e.name,/^[A-Za-z0-9._+-]+\.jar$/);
    assert.equal(new URL(e.url).protocol,'https:');
    const pathToJar=path.join(cache||path.join(moduleRoot,'downloads'),e.name);
    if (!cache && !fs.existsSync(pathToJar)) {
        const temp=pathToJar+'.'+crypto.randomUUID()+'.pending';
        try {
            run(process.platform==='win32'?'curl.exe':'curl',['--fail','--silent','--show-error','--location','--proto','=https',
                '--max-time','150','--retry','2','-A','SoilCompatibilityTest/0.1 (https://github.com/Relic0Star/soil)',
                '--output',temp,e.url]);
            verify(temp,e.sha256);
            fs.copyFileSync(temp,pathToJar,fs.constants.COPYFILE_EXCL);
        } finally {
            if (fs.existsSync(temp)) fs.unlinkSync(temp);
        }
    }
    verify(pathToJar,e.sha256);
    selected.push([e.name,pathToJar,e.type]);
}
const mods=bundle||common?[]:['test-soilcheck.jar'];
if (where) mods.push('soilwhere-mod.jar');
if (mode==='regional') mods.push('test-region-roundtrip.jar');
for (const jar of mods) assert.ok(fs.existsSync(path.join(artifacts,jar)),'Build the test mod first: '+jar);
run(process.execPath,['test/integration/prepare.mjs',fs.realpathSync(base),test,modeMods]);
assert.equal(fs.readFileSync(path.join(test,'.regionforge-test-only'),'utf8').trim(),'Disposable test server.');
assert.match(fs.readFileSync(path.join(test,'eula.txt'),'utf8'),/^eula=false\s*$/m);
const java=process.env.JAVA_HOME?path.join(process.env.JAVA_HOME,'bin',process.platform==='win32'?'java.exe':'java'):'java';
run(java,['-jar',path.join(artifacts,'soil-plugins-installer.jar'),test,path.join(moduleRoot,'downloads')]);
for (const name of mods) fs.copyFileSync(path.join(artifacts,name),path.join(test,'mods',name),fs.constants.COPYFILE_EXCL);
if (!bundle && !common) for (const kind of ['bukkit','spigot','paper','interop']) {
    const name='test-'+kind+'.jar';
    fs.copyFileSync(path.join(artifacts,name),path.join(test,'plugins',name),fs.constants.COPYFILE_EXCL);
}
if (where) fs.copyFileSync(path.join(artifacts,'soilwhere-plugin.jar'),
    path.join(test,'plugins/soilwhere-plugin.jar'),fs.constants.COPYFILE_EXCL);
if (quiet) fs.copyFileSync(path.join(artifacts,'soilquietstop-plugin.jar'),
    path.join(test,'plugins/soilquietstop-plugin.jar'),fs.constants.COPYFILE_EXCL);
if (display) {
    fs.copyFileSync(path.join(artifacts,'soilplaceholders-plugin.jar'),
        path.join(test,'plugins/soilplaceholders-plugin.jar'),fs.constants.COPYFILE_EXCL);
    const data=path.join(test,'plugins/SoilPlaceholders');
    fs.mkdirSync(data);
    fs.writeFileSync(path.join(data,'permissions.properties'),
        bundle?'native=soilwhere.position\nalias=soilbundle.where\nmissing=soilbundle.missing\n':
            'secret=soil.secret\nbuild=soil.mapped\nnative=soilcheck.granted\nmissing=soil.missing\n',{flag:'wx'});
}
const preset=['full-stack','full-utility'].includes(profile)?'--common':['essentials-chat','essentials-play'].includes(profile)?'--essentials':null;
if (preset) {
    const folder=cache||path.join(moduleRoot,'downloads');
    const available=preset!=='--common'||fs.readFileSync(path.join(moduleRoot,'runtime-resources/META-INF/soil-profiles/authme-5.7.0.lock'),'utf8')
        .split(/\r?\n/).filter(l=>l.startsWith('runtime ')).every(l=>fs.existsSync(path.join(folder,l.split(' ')[2])));
    run(java,['-jar',path.join(artifacts,'soil-plugins-installer.jar'),preset,test,...(cache||available?[folder]:[])]);
}
for (const [name,source,type] of selected) {
    if(preset) {
        verify(path.join(test,'plugins',name),selections.find(p=>p.name===name).sha256);
        continue;
    }
    const dest=type==='forge'?path.join(test,'mods'):
        path.join(test,'plugins',name.startsWith('Expansion-')?'PlaceholderAPI/expansions':'');
    fs.mkdirSync(dest,{recursive:true});
    fs.copyFileSync(source,path.join(dest,name),fs.constants.COPYFILE_EXCL);
}
if (cmi) {
    const data=path.join(test,'plugins/CMILib');
    fs.mkdirSync(data);
    fs.writeFileSync(path.join(data,'config.yml'),'Language: EN\nLanguageDownload: false\nAutoUpdate: false\n',{flag:'wx'});
}
if (profile.startsWith('cmilib')) {
    const compiler=cmd=>process.env.JAVA_HOME?path.join(process.env.JAVA_HOME,'bin',cmd+(process.platform==='win32'?'.exe':'')):cmd;
    const src=path.join(moduleRoot,'test/cmilib-api');
    const dest=fs.mkdtempSync(path.join(artifacts,'cmilib-consumer-'));
    const dependency=selected.find(([name])=>name.startsWith('CMILib'))[0];
    const cp=[path.join(test,'soil-libs','*'),path.join(test,'plugins',dependency)].join(path.delimiter);
    run(compiler('javac'),['-g:none','-proc:none','-encoding','UTF-8','--release','17','-cp',cp,'-d',dest,path.join(src,'LibraryProbe.java')]);
    const jar='test-library-probe-'+profile+'.jar';
    run(compiler('jar'),['--create','--file',path.join(artifacts,jar),'--no-manifest','--date=2000-01-01T00:00:00Z',
        '-C',dest,'example/soilprobe','-C',src,'plugin.yml']);
    fs.copyFileSync(path.join(artifacts,jar),path.join(test,'plugins',jar),fs.constants.COPYFILE_EXCL);
}
if (auth) {
    const profileName=legacyAuth(profile)?'authme-6.1.0-spigot-legacy':'authme-5.7.0';
    const lock=fs.readFileSync(path.join(moduleRoot,'runtime-resources/META-INF/soil-profiles',profileName+'.lock'),'utf8');
    const folder=cache||path.join(moduleRoot,'downloads');
    const cached=lock.trim().split(/\r?\n/).filter(l=>l.startsWith('runtime ')).every(l=>fs.existsSync(path.join(folder,l.split(' ')[2])));
    if (authOnly(profile)) assert.ok(cached,'Incomplete local AuthMe cache');
    if(!preset) run(java,['-jar',path.join(artifacts,'soil-plugins-installer.jar'),'--authme',test,...(cache||cached?[folder]:[])]);
    // No MaxMind account or external location service is needed for the fixture.
    const data=path.join(test,'plugins/AuthMe');
    fs.mkdirSync(data);
    fs.writeFileSync(path.join(data,'config.yml'),authConfig(profile),{flag:'wx'});
}
if (mode==='regional' || guardedMods) {
    fs.writeFileSync(path.join(test,'config/regionforge.properties'),'workers=4\ntrusted-mods=\ncompatibility-profile=strict\n');
}
console.log('Prepared',profile,'with eula=false. Start only after accepting the Minecraft EULA in this test copy.');

import assert from 'node:assert/strict';
import {createHash} from 'node:crypto';
import fs from 'node:fs';
import path from 'node:path';

const read=p=>fs.readFileSync(new URL('../'+p,import.meta.url),'utf8');
const digest=data=>createHash('sha256').update(data).digest('hex');
const manifest=[...JSON.parse(read('test/plugins.json')),...JSON.parse(read('test/common-plugins.json'))];
export const profiles=['essentials','essentials-chat','essentials-play','essentials-forge','authme','authme-legacy','cmilib','cmilib-1596','common-stack','full-stack','full-forge','full-utility'];
export const loadTrials=['common-24','common-24-repeat'];
export const regression=[
    ['bridge','first'],['bridge','returning'],['default','first'],['external','first'],['regional','first'],
    ['common','first'],['common','returning'],['guard','store'],['guard','restore'],['worldedit','first'],['extras','first'],
    ['forgeperms','store'],['forgeperms','restore'],['luckperms','store'],['luckperms','restore']
];
export const knownPlatform='SEVERE: You are running a server that does not properly support Bukkit plugins. Bukkit plugins should not be used with Forge/Fabric mods! For Forge: Consider using ForgeEssentials, or SpongeForge + Nucleus.';
// Focused controls, separate from the pinned multi-plugin release matrix.
export const authOnly=mode=>mode==='authme-only'||mode==='authme-legacy-only';
export const legacyAuth=mode=>mode==='authme-legacy'||mode==='authme-legacy-only';
export const guarded=mode=>authOnly(mode)||['authme','authme-legacy','common-stack','full-stack','full-forge','full-utility'].includes(mode);
export const withLibrary=mode=>['cmilib','cmilib-1596','common-stack','full-stack','full-forge','full-utility'].includes(mode);
export const withChat=mode=>['essentials-chat','essentials-play','full-stack','full-forge','full-utility'].includes(mode);
export const nativePermissions=mode=>['essentials-forge','full-forge'].includes(mode);
export const dualLogin=mode=>mode==='full-forge'||mode==='full-utility';
export const authConfig=mode=>'Protection:\n    geoIpDatabase:\n        enabled: false\n'+
    (dualLogin(mode)?'settings:\n    restrictions:\n        maxRegPerIp: 2\n':'');
export function selectedPlugins(mode) {
    assert.ok(profiles.includes(mode)||authOnly(mode));
    const names=authOnly(mode)?[]:['PlaceholderAPI-2.11.6.jar'];
    if (!authOnly(mode) && !mode.startsWith('cmilib')) names.push('Vault.jar','EssentialsX-2.21.2.jar','EssentialsXSpawn-2.21.2.jar',
        nativePermissions(mode)?'LuckPerms-Forge-5.4.102.jar':'LuckPerms-Bukkit-5.5.103.jar');
    if (withChat(mode)) names.push('EssentialsXChat-2.21.2.jar');
    if (withLibrary(mode)) names.push(mode==='cmilib-1596'?'CMILib1.5.9.6.jar':'CMILib1.6.1.6.jar');
    if (guarded(mode)) names.push(legacyAuth(mode)?'AuthMe-6.1.0-Spigot-Legacy.jar':'AuthMe-5.7.0.jar');
    return names.map(name=>{
        const plugin=manifest.find(e=>e.name===name);
        assert.ok(plugin,name);
        return plugin;
    });
}
// These four mods are already pinned by SHA-512 in the Forge integration
// manifest. The earlier four-mod regression supplied their SHA-256 receipts.
export function utilityMods() {
    const refs=JSON.parse(read('test-results.json')).extraForgeModsSha256;
    const list=JSON.parse(read('../test/integration/mods.json')).filter(m=>['clumps','jade','ferrite-core','modernfix'].includes(m.slug));
    assert.equal(list.length,4);
    const files={};
    for(const {slug,filename} of list) {
        const sha=refs[slug.replace('-','')];
        assert.match(sha,/^[a-f0-9]{64}$/);
        files['mods/'+filename]=sha;
    }
    return files;
}
export function inventory(mode,build) {
    assert.ok(profiles.includes(mode)||authOnly(mode));
    const files={};
    for(const name of ['mods/regionforge-1.20.1-0.5.9.jar','mods/soil-plugins-1.20.1-0.1.5.jar','soil-libs/soil-runtime-1.20.1-0.1.5.jar'])
        files[name]=build[path.basename(name)];
    function libraries(lock,dir) {
        for (const line of read(lock).split(/\r?\n/).filter(l=>l.startsWith('runtime '))) {
            const [,sha,name]=line.split(' ');
            files[dir+name]=sha;
        }
    }
    if(mode==='full-utility')Object.assign(files,utilityMods());
    libraries('dependencies.lock','soil-libs/');
    if (guarded(mode)) libraries('runtime-resources/META-INF/soil-profiles/authme-'+
        (legacyAuth(mode)?'6.1.0-spigot-legacy':'5.7.0')+'.lock','soil-libs/authme/');
    for (const plugin of selectedPlugins(mode))
        files[(plugin.type==='forge'?'mods/':'plugins/')+plugin.name]=plugin.sha256;
    if(mode.startsWith('cmilib')) {
        const probe='test-library-probe-'+mode+'.jar';
        files['plugins/'+probe]=build[probe];
    }
    for (const sha of Object.values(files)) assert.match(sha,/^[a-f0-9]{64}$/);
    return files;
}
export const receipt=files=>digest(Object.keys(files).sort().map(k=>files[k]+'  '+k+'\n').join(''));

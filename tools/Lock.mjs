// Recreate the download lock using the original, unmodified Forge installer
// profiles, pinned Mojang 1.20.1 metadata and a clean, completed installation.
import fs from 'node:fs';
import path from 'node:path';
import crypto from 'node:crypto';
import assert from 'node:assert/strict';
const [profiles,metadata,server]=process.argv.slice(2);
if(!server) throw Error('node tools/Lock.mjs <unpacked Forge installer> <1.20.1.json> <clean Forge server>');
const read=p=>JSON.parse(fs.readFileSync(p,'utf8'));
const downloads=new Map();
for(const name of ['install_profile.json','version.json']){
    for(const lib of read(path.join(profiles,name)).libraries){
        const item=lib.downloads.artifact;
        downloads.set(item.path,item);
    }
}
const mc=read(metadata);
assert.equal(mc.id,'1.20.1');
downloads.set('net/minecraft/server/1.20.1/server-1.20.1.jar',mc.downloads.server);
downloads.set('net/minecraft/server/1.20.1-20230612.114412/server-1.20.1-20230612.114412-mappings.txt',mc.downloads.server_mappings);
let lock='# SHA256\tbytes\tpath below libraries/\tupstream URL\n';
for(const [relative,record] of [...downloads].sort(([a],[b])=>a<b?-1:a>b?1:0)){
    const data=fs.readFileSync(path.join(server,'libraries',relative));
    const hash=alg=>crypto.createHash(alg).update(data).digest('hex');
    assert.equal(record.size,data.length,relative);
    assert.equal(record.sha1,hash('sha1'),relative);
    assert.ok(record.url.startsWith('https://'));
    lock+=[hash('sha256'),data.length,relative,record.url].join('\t')+'\n';
}
fs.mkdirSync('tools/installer',{recursive:true});
fs.writeFileSync('tools/installer/libraries.tsv',lock);
console.log('Verified',downloads.size,'upstream artifacts');
const base=path.join(server,'libraries');
const jars=fs.readdirSync(base,{recursive:true}).filter(p=>p.endsWith('.jar')).map(p=>p.replaceAll('\\','/')).sort();
let runtime='# SHA256\tbytes\tinstalled JAR in libraries/\n';
for(const item of jars){
    const data=fs.readFileSync(path.join(base,item));
    runtime+=[crypto.createHash('sha256').update(data).digest('hex'),data.length,item].join('\t')+'\n';
}
fs.writeFileSync('tools/installer/runtime.tsv',runtime);
console.log('Indexed',jars.length,'installed jars');

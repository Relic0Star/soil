// Render only validated, anonymous measurements. No script or network calls in the report.
import assert from 'node:assert/strict';
import {readFileSync,realpathSync,writeFileSync} from 'node:fs';
import {spawnSync} from 'node:child_process';
import {fileURLToPath} from 'node:url';
import {quantiles,verifyCrowd} from '../plugin-bridge/test/common-load.mjs';
import {loadTrials,profiles as plannedProfiles,regression,selectedPlugins,utilityMods} from '../plugin-bridge/test/common-profiles.mjs';
import {expectedRegistry,expectedEdit} from '../plugin-bridge/test/registry-proof.mjs';
import {expectedInteractions,interactionChecks} from '../plugin-bridge/test/interaction-proof.mjs';
import {audienceCounts} from '../plugin-bridge/test/viewer-proof.mjs';
import {cases} from '../test/integration/cases.mjs';

const root=new URL('../',import.meta.url);
const file=key=>new URL(key,root);

// These checks cover the claims and labels used in the page. The CLI also
// verifies the individual records and inventories with the full suite tools.
function checkScope(evidence,index) {
    assert.deepEqual([index.version,index.game,index.forge,index.java],['0.5.9','1.20.1','47.4.32',17]);
    assert.deepEqual([evidence.regionForge,evidence.minecraft,evidence.forge,evidence.java,evidence.pluginBridge],
        [index.version,index.game,index.forge,index.java,'0.1.5'],'Wrong core or plugin report version');
    assert.equal(index.cases.length,147);
    assert.deepEqual(index.cases.map(c=>c.id),cases().map(c=>c.id),'Wrong core suite');
    assert.match(index.modSha256,/^[a-f0-9]{64}$/);
    assert.equal(evidence.sha256['regionforge-1.20.1-0.5.9.jar'],index.modSha256,'Core digest mismatch');
    for(const name of ['soil-plugins-installer.jar','soil-server-setup.jar','soil-plugins-1.20.1-0.1.5.jar',
            'soil-runtime-1.20.1-0.1.5.jar'])assert.match(evidence.sha256[name],/^[a-f0-9]{64}$/,name);
    assert.deepEqual(evidence.profiles.map(p=>p.mode),plannedProfiles);
    assert.deepEqual(evidence.crowd.map(p=>p.mode),loadTrials);
    assert.deepEqual(evidence.regressions.map(r=>[r.fixture,r.run]),regression);
    for(const p of [...evidence.profiles,...evidence.crowd]) {
        const mode=loadTrials.includes(p.mode)?'full-stack':p.mode;
        assert.deepEqual(p.plugins,selectedPlugins(mode).map(e=>e.name));
        assert.deepEqual(p.starts.map(s=>[s.restart,s.code]),[[false,0],[true,0]]);
        const cacheOff=loadTrials.includes(p.mode)||mode==='authme'||mode==='authme-legacy';
        for(const start of p.starts)assert.equal(start.checks.filter(c=>c==='authme-sqlite-cache-off').length,
            Number(cacheOff),'SQLite registration settings do not match this profile');
        if(mode==='full-utility') {
            assert.deepEqual(p.forgeMods,Object.keys(utilityMods()).map(n=>n.slice('mods/'.length)));
            assert.ok(p.starts.every(s=>s.checks.includes('four-mod-strict-dimension-guard')));
        } else assert.equal(p.forgeMods,undefined);
        if(p.plugins.some(n=>n.startsWith('AuthMe-')))
            assert.equal(p.authMeInventoryDependency,mode==='authme-legacy'?'PacketEvents':'ProtocolLib');
    }
    for(const trial of evidence.crowd) {
        assert.equal(trial.load.length,2);
        trial.load.forEach((pass,i)=>verifyCrowd(pass,i===1));
    }
    assert.notDeepEqual(evidence.crowd[0].load,evidence.crowd[1].load);
    const edit=evidence.regressions.find(r=>r.fixture==='worldedit');
    assert.equal(edit.strictPass,true);
    assert.equal(edit.checks,68);
    assert.deepEqual(edit.editedContainers,expectedEdit);
    for(const row of evidence.regressions.filter(r=>r.fixture==='bridge')) {
        assert.equal(row.strictPass,true);
        assert.deepEqual(row.registry,expectedRegistry(row.run==='returning'));
        assert.deepEqual(row.interactions,expectedInteractions);
        assert.equal(row.checks,interactionChecks+(row.run==='returning'?85:84));
        assert.deepEqual(row.audience,audienceCounts);
    }
}

function renderActivity(runs) {
    const tests=['steady','walk','farm'],labels=['常规指令','跨区移动','移动与农场'];
    const modes=['forgeperms','luckperms'];
    assert.deepEqual(runs.map(r=>[r.kind,r.mode]),tests.flatMap(k=>modes.map(m=>[k,m])));
    const number=n=>{assert.ok(Number.isFinite(n)&&n>=0);return n.toFixed(2)};
    const count=n=>{assert.ok(Number.isSafeInteger(n)&&n>=0);return n.toLocaleString('en-US')};
    const title=r=>`${count(r.clients)} 人${labels[tests.indexOf(r.kind)]} · ${r.mode==='forgeperms'?'Forge':'Bukkit'}`;
    const table=runs.map(r=>{
        assert.equal(r.clients,r.kind==='steady'?24:40);
        assert.equal(r.samples.length,r.kind==='steady'?6:12);
        assert.equal(r.windows,r.samples.length);
        assert.equal(r.minTps,Math.min(...r.samples.map(w=>w.tps)));
        assert.equal(r.maxIntervalMs,Math.max(...r.samples.map(w=>w.intervalMax)));
        assert.equal(r.highestWorkP95Ms,Math.max(...r.samples.map(w=>w.workP95)));
        assert.equal(r.intervalsOver100Ms,r.samples.reduce((n,w)=>n+w.intervalOver100,0));
        const late=r.intervalsOver100Ms?' class="delayed"':'';
        return `<tr><th scope="row">${title(r)}</th><td>${number(r.minTps)}</td><td>${number(r.highestWorkP95Ms)}</td><td>${number(r.maxIntervalMs)}</td><td${late}>${count(r.intervalsOver100Ms)}</td></tr>`;
    }).join('');
    const details=runs.map(r=>{
        const rows=r.samples.map((v,i)=>`<tr><th scope="row">${i+1}</th><td>${number(v.tps)}</td><td>${number(v.workP95)}</td><td>${number(v.intervalMax)}</td><td>${count(v.intervalOver100)}</td></tr>`).join('');
        const walk=r.kind==='steady'?'':`每个客户端移动 ${count(r.blocksPerPlayer)} 格，服务端确认 ${count(r.confirmedCrossings)} 次跨界，位置纠正 ${count(r.corrections)} 次。`;
        const farm=r.kind==='farm'?`另加载 ${count(r.cows)} 头牛和 ${count(r.hoppers)} 个漏斗，结束时核对 ${count(r.items)} 件物品，累计转移 ${count(r.transferred)} 件。`:'';
        return `<details class="activity"><summary>${title(r)}<span>${r.windows} 个窗口 · 指令批次最慢 ${count(r.slowestBatchMs)} ms</span></summary>
<p>收到 ${count(r.commandReplies)} 条指令回复，异步权限检查返回 ${count(r.asyncPermissionReplies)} 次。${walk}${farm}</p>
<table class="ticks" aria-label="${title(r)}的逐窗口数据"><thead><tr><th>窗口</th><th>TPS</th><th>工作 p95<br>ms</th><th>最长间隔<br>ms</th><th>超过 100 ms<br>次数</th></tr></thead><tbody>${rows}</tbody></table></details>`;
    }).join('\n');
    return `<section id="activity">
<h2>两种权限后端的 24 人和 40 人短测</h2>
<p>单独部署 LuckPerms 的 Forge 版或 Bukkit 版，使用测试插件和模组交叉检查授权、撤权、重连与区域查询。每组独立开服。此处没有安装上方的整套八插件。</p>
<table class="comparison" aria-label="多人负载按权限后端对照"><thead><tr><th>场景与权限后端</th><th>最低<br>TPS</th><th>工作 p95<br>峰值 ms</th><th>最长间隔<br>ms</th><th>超过 100 ms<br>次数</th></tr></thead><tbody>${table}</tbody></table>
<p class="caption">每个窗口取最近 100 个完整刻间隔。低 TPS 与长间隔反映不同的卡顿情况。超时次数只统计采样窗口，点开各行可查看明细。指令耗时按一整批的最后一条回复计算。</p>
${details}
<p class="caution">这些本机回环客户端只执行预设动作。JVM 可见 6 个处理器，最大堆 2,800 MiB，视距和模拟距离均为 4。短测结果不能推算整合包的长期在线人数。</p>
</section>`;
}

export function renderPluginReport(evidence,index,runs) {
checkScope(evidence,index);
const installer=evidence.sha256['soil-plugins-installer.jar'];
const core=index.modSha256;
const starts=evidence.profiles.flatMap(row=>row.starts);
const sum=(rows,read)=>rows.reduce((total,row)=>total+read(row),0);
const fixed=n=>n.toFixed(2);
const min=arr=>Math.min(...arr);
const max=arr=>Math.max(...arr);
const trials=evidence.crowd.flatMap(({load},i)=>load.map(p=>({
    ...p,group:String.fromCharCode(65+i),stage:p.restart?'重启登录':'首次注册',
    auth:quantiles(p.authentication),cmd:quantiles(p.commands),ticks:p.windows.map(w=>w.rows[0])
})));
const rows=trials.flatMap(p=>p.ticks);
const lowest=min(rows.map(t=>t.tps));
const largest=max(rows.map(t=>t.workP95));
const accounts=sum(trials.filter(p=>!p.restart),p=>p.sessions);
const rejected=evidence.authFailures.rejected.length;
const failed=evidence.regressions.filter(p=>!p.strictPass);
const viewerRuns=evidence.regressions.filter(p=>p.fixture==='bridge');
assert.equal(viewerRuns.length,2);
const [first,returning]=viewerRuns;
const restored=returning.registry;
assert.equal(first.registry.after,restored.before,'Reloaded tag did not survive restart');
const replacement=sum(viewerRuns,r=>r.audience.replacement);
const solo=sum(viewerRuns,r=>r.audience.solo);
const oversized=sum(viewerRuns,r=>r.audience.oversizedShared);
assert.equal(replacement,2);
assert.equal(failed.length,1);
assert.equal(failed[0].fixture,'extras');
assert.equal(failed[0].platformWarnings,1);
assert.equal(failed[0].code,0);

const metrics=[
    {id:'auth',name:'注册与登录',description:'从发送注册或登录指令到客户端收到成功提示。每轮 24 个样本，不含建立连接和等待上一批玩家的时间。'},
    {id:'cmd',name:'日常命令',description:'从发送指令到收到对应回复。每轮 432 个样本，包含 288 次 ping 和 144 次余额查询。'}
];
function chart(metric) {
    const values=trials.map(p=>p[metric.id][1]);
    const peak=max(values),step=peak>100?50:peak>30?10:peak>12?5:2;
    const scale=Math.ceil(peak/step)*step;
    const labels=Array.from({length:5},(_,i)=>`<span>${Number((scale*i/4).toFixed(2))}</span>`).join('');
    const bars=trials.map((p,i)=>{
        const value=values[i];
        return `<div class="bar${value===peak?' peak':''}"><div class="name">${p.group} · ${p.stage}</div>
<div class="track"><div class="fill" style="width:${(100*value/scale).toFixed(5)}%" aria-hidden="true"></div>
<span class="value" style="left:${(100*value/scale).toFixed(5)}%">${value} ms</span></div></div>`;
    }).join('\n');
    return `<figure data-picture class="chart ${metric.id}" aria-labelledby="heading-${metric.id}" data-limit="${scale}">
<figcaption id="heading-${metric.id}">${metric.name}的 p95 为 <strong>${min(values)}–${peak} ms</strong></figcaption>
<p class="caption">${metric.description}</p>
<div class="bars">${bars}<div class="axis" aria-hidden="true">${labels}</div></div>
<p class="caption">横轴从 0 开始，单位为毫秒。深色标出最高的 p95，数值相同的轮次一并标出。每轮的 p95 取排序后第 ⌈95% × 样本数⌉ 个值。</p>
</figure>`;
}
const sections=trials.map(p=>{
    const detail=p.ticks.map((row,index)=>`<tr><th scope="row">${index+1}</th><td>${fixed(row.tps)}</td><td>${fixed(row.workMs)}</td><td>${fixed(row.workP95)}</td><td>${fixed(row.workMax)}</td><td>${fixed(row.intervalMax)}</td></tr>`).join('');
    const join=p.joinHealth[0],worst=max(p.ticks.map(t=>t.workP95));
    return `<details class="sample"><summary>${p.group} · ${p.stage} <span>最低 ${fixed(min(p.ticks.map(r=>r.tps)))} TPS · 工作耗时 p95 最高 ${fixed(worst)} ms</span></summary>
<p>最后一批登录完成时，最近 100 tick 为 ${fixed(join.tps)} TPS，最长 tick 间隔 ${fixed(join.intervalMax)} ms。下表为所有客户端在线后的六个窗口，耗时和间隔单位均为毫秒。</p>
<table class="ticks"><thead><tr><th>窗口</th><th>TPS</th><th>工作均值</th><th>工作 p95</th><th>工作峰值</th><th>间隔峰值</th></tr></thead><tbody>${detail}</tbody></table>
<p>认证响应 p50 / p95 / 最大值为 ${p.auth.join(' / ')} ms。命令响应为 ${p.cmd.join(' / ')} ms。${p.balancesVerified} 个余额、${p.movementChecks} 次移动和 ${p.messagesReceived} 份聊天投递均已核对。</p>
</details>`;
}).join('\n');
const profiles=new Map([
    ['essentials','EssentialsX 与 Spawn'],
    ['essentials-chat','EssentialsXChat 与记分板'],
    ['essentials-play','工具包、禁言与离线邮件'],
    ['essentials-forge','EssentialsX 与 Forge 权限'],
    ['authme','AuthMe 5.7.0'],
    ['authme-legacy','AuthMe 6.1.0 Spigot Legacy'],
    ['cmilib','CMILib 1.6.1.6'],
    ['cmilib-1596','CMILib 1.5.9.6'],
    ['common-stack','七插件组合'],
    ['full-stack','八插件预设'],
    ['full-forge','Forge 权限与双人认证隔离'],
    ['full-utility','八插件与四个 Forge 模组']
]);
const matrix=evidence.profiles.map(p=>{
    assert.ok(profiles.has(p.mode));
    return `<tr><th scope="row">${profiles.get(p.mode)}</th>${p.starts.map(s=>`<td>${s.checks.length}</td>`).join('')}<td>${sum(p.starts,s=>s.platformWarnings)}</td></tr>`;
}).join('');
const totalRows=sum(starts,s=>s.checks.length);
const doc=`<!doctype html>
<html lang="zh-CN">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<meta name="color-scheme" content="light">
<meta http-equiv="Content-Security-Policy" content="default-src 'none'; style-src 'unsafe-inline'; base-uri 'none'; form-action 'none'">
<title>Soil ${evidence.regionForge} · Forge 与插件兼容层 ${evidence.pluginBridge} 实测</title>
<style>
:root{--ink:#192c2a;--dim:#526864;--accent:#016d58;--alert:#913921;--paper:#fff;--ground:#f6f6f1;--line:#d6ded7;--m-state:140ms;--m-ease:ease-out}
*{box-sizing:border-box}body{margin:0;background:var(--ground);color:var(--ink);font:16px/1.65 system-ui,"Microsoft YaHei","PingFang SC",sans-serif;font-variant-numeric:tabular-nums}
main{max-width:1110px;margin:auto;padding:30px 38px 54px}.brand,nav,.stats,.lead{display:flex;justify-content:space-between;align-items:baseline;gap:12px 24px;flex-wrap:wrap}
.brand{padding-bottom:17px;border-bottom:1px solid var(--ink);letter-spacing:.01em;font-size:14px;color:var(--dim)}
.brand b{color:var(--accent);font:800 25px/1.15 Georgia,serif;letter-spacing:-.03em}
nav{justify-content:start;font-size:14px}a{color:var(--accent);text-underline-offset:4px}
h1,h2,h3,p,figure,fieldset{margin:0}h1{font-size:clamp(28px,4vw,45px);line-height:1.26;font-weight:720;letter-spacing:-.025em}
h2,figcaption{font-size:clamp(21px,2.55vw,28px);line-height:1.45;font-weight:650;letter-spacing:-.012em}
.lead{margin-top:28px}.lede{font-size:17px;margin:10px 0 20px;max-width:51em}
.stats{border-block:1px solid var(--line);padding:19px 0;align-items:start;display:grid;grid-template-columns:1fr 1fr 1fr;gap:20px}
.stats p{font-size:14px;color:var(--dim)}.stats strong{display:block;font-size:clamp(24px,3.2vw,36px);font-weight:650;color:var(--ink);line-height:1.3}
.stats p:first-child strong{color:var(--accent)}
.caution{border-left:3px solid #b2553c;padding:1px 0 1px 14px;color:var(--alert);font-size:15px;margin-top:20px}
section{padding-top:32px}section>p{margin-top:8px}section+section{margin-top:32px;border-top:1px solid var(--line)}
.caption,footer,.axes,details p{color:var(--dim);font-size:14px;line-height:1.7}.caption{margin-top:7px}
fieldset{min-width:0;padding:23px 26px 20px;background:var(--paper);border:1px solid var(--line);margin-top:16px}
legend{position:absolute;clip-path:inset(100%);width:1px;height:1px;overflow:hidden}
input[type=radio]{margin:0 6px 0 0;accent-color:var(--accent);width:16px;height:16px;vertical-align:middle}
label{font-size:15px;padding-bottom:3px;color:var(--dim);cursor:pointer;vertical-align:middle;transition:color var(--m-state) var(--m-ease)}
label+input[type=radio]{margin-left:20px}input:checked+label{font-weight:700;color:var(--accent);border-bottom:2px solid currentColor}
:focus-visible{outline:3px solid #007560;outline-offset:4px}figure{display:none;padding-top:22px}
#auth:checked~.auth,#cmd:checked~.cmd{display:block}
figcaption strong{color:var(--accent);white-space:nowrap}.bars{--name:118px;--end:80px;margin:23px 0 17px}
.bar{display:grid;position:relative;grid-template-columns:var(--name) minmax(0,1fr);align-items:center;min-height:46px;padding-right:var(--end)}
.name{font-weight:550;font-size:15px}.track{height:100%;position:relative;border-left:1px solid #829991;background:linear-gradient(90deg,transparent calc(100% - 1px),#dee5df 0) repeat-x;background-size:25% 100%}
.fill,.value{position:absolute;top:50%;transform:translateY(-50%)}.fill{height:15px;background:#819990}.value{font-size:15px;font-weight:650;white-space:nowrap;padding-left:8px}
.peak .fill{background:var(--accent);height:21px}.peak .name,.peak .value{color:var(--accent);font-weight:750}
.axis{display:flex;justify-content:space-between;margin:4px var(--end) 0 var(--name);font-size:12px;color:var(--dim)}.axis span{width:0;display:flex;justify-content:center}
details{margin:0;border-bottom:1px solid var(--line)}.sample:first-of-type{margin-top:16px;border-top:1px solid var(--line)}
summary{padding:14px 3px;cursor:pointer;color:var(--accent);font-weight:650}summary span{color:var(--dim);font-size:14px;font-weight:400;float:right}
details p{margin:4px 0 12px}table{border-collapse:collapse;width:100%;font-size:15px;line-height:1.5;margin:16px 0 12px}
td,th{text-align:right;padding:9px 10px;border-bottom:1px solid var(--line);font-weight:450}th:first-child{text-align:left;padding-left:0;overflow-wrap:anywhere}td:last-child,th:last-child{padding-right:0}
thead th{font-size:14px;color:var(--dim);font-weight:650;border-bottom:1px solid #a2b4ad}
.ticks{table-layout:fixed}.ticks th:first-child{width:9%}.ticks th:nth-child(2){width:13%}
li{margin:8px 0}ul{padding-left:22px}footer{margin-top:30px;padding-top:16px;border-top:1px solid var(--line)}
footer code{overflow-wrap:anywhere;font-size:12px}code{font: .94em ui-monospace,Consolas,monospace;overflow-wrap:anywhere}
.comparison{table-layout:fixed}.comparison th:first-child{width:33%}
.comparison tr:nth-child(odd) th,.comparison tr:nth-child(odd) td{border-top:1px solid #9eafa5}
.comparison .delayed{color:var(--alert);font-weight:700}.activity:first-of-type{border-top:1px solid var(--line);margin-top:16px}
@media(max-width:700px){
 main{padding:19px 17px 28px}.brand{gap:10px;font-size:13px}.lead{margin-top:23px;gap:8px}nav{gap:16px}
 .lede{font-size:15px}.stats{grid-template-columns:1fr 1fr;gap:13px}.stats p:first-child{grid-column:1/-1}
 .stats p:first-child strong{font-size:33px}.stats p{font-size:13px}.stats strong{font-size:23px}
 section{padding-top:23px}section+section{margin-top:26px}fieldset{padding:17px 12px}
 .bars{--name:0px;--end:68px;margin:14px 0 20px}.bar{display:block;padding-top:4px}
 .track{height:30px}.fill{height:12px}.peak .fill{height:17px}.value{font-size:14px;padding-left:6px}
 .name{font-size:14px}.axis{padding-left:2px;font-size:11px}
 .caption,details p,.caution{font-size:14px}summary span{display:block;float:none;font-size:13px;padding-left:18px}
 table{font-size:13px}td,th{padding:9px 4px}thead th{font-size:12px}
 .comparison td,.comparison th{padding:8px 2px;font-size:clamp(10px,3vw,13px)}
 .comparison th:first-child{width:31%}.comparison th:nth-child(2){width:14%}
 .comparison thead th{font-size:11px}.activity p{font-size:14px}
 .matrix{table-layout:fixed}.matrix th:first-child{width:49%}.ticks td,.ticks th{font-size:12px;padding:7px 1px}
 .ticks td{font-size:clamp(10px,3.15vw,13px)}.ticks th:first-child{width:11%}.ticks th:nth-child(2){width:15%}
}
@media(prefers-reduced-motion:reduce){*{transition:none!important}}
@media print{body{background:white}main{padding:0}figure{display:block;break-inside:avoid}nav,input,label{display:none}*{print-color-adjust:exact}}
</style>
</head>
<body>
<main>
<header>
<div class="brand"><b>Soil ${evidence.regionForge}</b><span>Minecraft ${evidence.minecraft} · Forge ${evidence.forge} · Java ${evidence.java} · 兼容层 ${evidence.pluginBridge}</span></div>
<div class="lead"><h1>Forge 与常用插件实服验证</h1><nav aria-label="页内导航"><a href="#load">认证负载</a><a href="#activity">多人活动</a><a href="#registry">模组互通</a><a href="#checks">版本与功能</a><a href="#limits">开服须知</a></nav></div>
<p class="lede">在两个独立测试服中同时启用 EssentialsX、Spawn、Chat、AuthMe、CMILib、LuckPerms、Vault 和 PlaceholderAPI。首组数据来自八插件组合。另在六个独立副本中核对两种权限后端的 24 人和 40 人表现。</p>
<div class="stats">
<p><strong>${fixed(lowest)} TPS</strong>${rows.length} 个 100 tick 窗口的最低值</p>
<p><strong>${max(trials.map(p=>p.liveClients))} 个客户端</strong>分批进入后同时在线</p>
<p><strong>${fixed(largest)} ms</strong>tick 工作耗时 p95 峰值</p>
</div>
<p class="caution">本机超平坦短测，视距与模拟距离均为 4。未模拟公网、持续生成区块或大型机器。CMI 本体尚未测试。</p>
</header>
<section id="load">
<h2>注册、登录和命令响应</h2>
<p>两组独立测试分别记为 A、B。每组分六批，每批 4 人同时注册。${accounts} 次注册和 ${accounts} 次重启登录均完成，另记录了 ${sum(trials,p=>p.commands.length).toLocaleString('en-US',{useGrouping:true})} 次日常命令响应。此处未加载下方混装场景中的四个 Forge 模组。</p>
<fieldset><legend>选择要比较的响应耗时</legend>
<input type="radio" name="metric" id="auth" checked><label for="auth">注册与登录</label>
<input type="radio" name="metric" id="cmd"><label for="cmd">日常命令</label>
${metrics.map(chart).join('\n')}
</fieldset>
<h3 style="margin-top:25px">每轮的 tick 和延迟明细</h3>
<p class="caption">每次采样至少间隔 105 tick，取最近 100 tick。工作耗时表示服务器执行任务的时间，tick 间隔还包含等待。20 TPS 对应每 tick 约 50 ms。</p>
${sections}
<p class="caption">4 个 JVM 可见处理器，最大堆 1850 MiB。本机协议客户端在回环地址使用临时离线连接。每轮都验证 24 个客户端仍能接收区块、保活与聊天消息。重启复用账号和余额。测试副本关闭 AuthMe 地理位置查询及语言包自动下载。两份 24 人副本均采用 SQLite，关闭了 AuthMe 的 DataSource.caching。</p>
</section>
${renderActivity(runs)}
<section id="registry">
<h2>模组物品、方块交互和标签重载</h2>
<p>基础回归中的插件桥测试使用一个专用 Forge 模组和一个调用 Bukkit 接口的测试插件。首次启动完成 ${first.checks} 项检查，重启完成 ${returning.checks} 项。这两次启动同时覆盖聊天、权限与区块请求。</p>
<ul>
<li>测试插件保留同一个方块标签引用。首次重载后，Bukkit 可识别的成员从 <code>${first.registry.before}</code> 变为 <code>${first.registry.after}</code>。重启后从 <code>${restored.before}</code> 变回 <code>${restored.after}</code>。重载前取得的成员集合保持不变。</li>
<li>方块快照保留完整的 <code>${restored.nativeBlock}</code> 标识。该方块没有对应的 Bukkit 材质，不会被当成空气或液体。</li>
<li>三层测试插件通过已声明的间接依赖取得同一个类。每次启动都验证 ${first.interactions.left} 次 Bukkit 左键和 ${first.interactions.right} 次右键事件。测试检查主副手、命中点、取消挖掘、分开控制方块与物品、换手与换方块后的实际结果。旁观者尝试打开两个箱子，客户端只收到获准的那一个窗口。</li>
<li>Forge 已拒绝的物品操作保持拒绝。模组通过 Soil 接口拦截自定义方块点击，插件分别放行和拦截带 Forge 附加数据的花岗岩，两次均核对落地方块。</li>
<li>两次停服后均核对玩家存档。模组齿轮有 ${restored.gear} 个，NBT 标记值为 ${restored.probe}。另外 ${restored.bricks} 个砖块的 Forge 附加数据值为 ${restored.capability}。重启后，服务端在重新设置物品前再次核对原槽位和方块。</li>
</ul>
<p class="caution">这里验证了普通物品编辑、拒绝覆盖受保护槽位和数据保留。没有验证任意插件直接编辑模组物品或自定义背包界面的能力。</p>
</section>
<section id="checks">
<h2>${evidence.profiles.length} 种组合完成首次启动和重启</h2>
<p>共 ${starts.length} 次启动，记录 ${totalRows} 个检查步骤。各组合有重复步骤，最后一列为两次启动的上游混合平台警告合计。此表单独统计常用插件组合，不计并发负载、基础回归和故障测试。</p>
<table class="matrix"><thead><tr><th>组合</th><th>首次</th><th>重启</th><th>警告</th></tr></thead><tbody>${matrix}</tbody></table>
<p class="caption">EssentialsX、Spawn 和 Chat 使用 2.21.2，预设中的 AuthMe 为 5.7.0，CMILib 为 1.6.1.6。6.1.0 Spigot Legacy 仅作实验。</p>
<ul>
<li>双人测试核对未登录玩家的移动、聊天、物品与命令限制，登录后再测飞行权限隔离、转账、传送和私信。</li>
<li>仅发送者在线时，插件用两种方式限定收件人。两次启动共 ${solo} 条消息只送达本人，控制台未收到副本。另拦截 ${oversized} 条超长的 Bukkit 或 Paper 消息改写，随后发送的正常消息均已送达。</li>
<li>Paper 聊天在首次启动和重启后各测一次。收件人断线重连时，旧私聊没有送到新连接。新连接共收到 ${replacement} 条后续公开消息，控制台也按接收范围显示内容。渲染器抛出异常、返回空值或输出过长时，整条消息被丢弃。</li>
<li>八插件与 Clumps、FerriteCore、Jade、ModernFix 同服运行时，核心仍对未经审核的模组保留维度并行限制。此组合单独做功能测试。</li>
<li>认证故障测试中，缺少或重复插件、缺少或改动依赖、额外依赖这 ${rejected} 种情况都在服务端就绪前停止启动。</li>
<li>WorldEdit 混合选区中的普通方块改为玻璃。停服后核对朝北箱子内的 8 个模组齿轮、槽位及自定义数据，旁边桶的战利品表和种子也保持原样。</li>
<li>${evidence.regressions.length} 次基础回归中有 ${evidence.regressions.length-failed.length} 次严格通过，包含上方的两次插件桥验证。两种权限后端的独立示例组合也完成撤权、占位符查询和等待关服。</li>
</ul>
<p class="caution"><b>旧组合的严格检查仍失败。</b> WorldEdit 与 EssentialsX 2.20.1 合装完成 ${failed[0].checks} 项检查并正常退出，日志保留一条 EssentialsX 的混合平台警告。2.21.2 也会发出同类警告，功能测试按原文单独计数。</p>
</section>
<section id="limits">
<h2>准备开服</h2>
<p>公开发行包只提供空服务端。默认不加载兼容层，<code>plugins/</code> 为空。需要插件时请停服备份，自行提供原件，再用 <code>start.bat</code> 或 <code>sh start.sh</code> 启动。源码中的 <code>plugin-bridge/COMMON.md</code> 说明各版本的范围和限制。</p>
<ul>
<li>原缓存设置的一次 24 人首启中，注册后有一名客户端登录超时。上表使用关闭缓存后的全新副本，每批四人，仍保留 30 秒超时。空服启动器仅为尚无数据目录的受测 AuthMe 初始化这一项，不改动已有配置。</li>
<li>AuthMe 5.7.0 缺少 ProtocolLib，6.1.0 Spigot Legacy 缺少 PacketEvents。两组日志均确认 <code>protectInventory</code> 自动停用。Soil 单独处理原版背包数据包，模组自定义界面与协议仍需逐个验证。</li>
<li>测试期间关闭了 LuckPerms 自动翻译下载，开服时的网络和依赖下载可能影响启动及停服耗时。</li>
<li>两个权限后端分开验证。八插件测试使用 Bukkit 版 LuckPerms。请勿同时安装 Forge 版和 Bukkit 版。</li>
<li>请在存档副本中用非 OP 账号测试授权与撤权。不要直接迁移测试服上的认证或网络设置。</li>
</ul>
</section>
<footer>原始摘要见源码中的 <code>plugin-bridge/common-results.json</code> 及 <code>docs/results/v0.5.9/clients.json</code>。可运行 <code>node tools/PluginReport.mjs --check</code> 重新核对本页。<br>
区域核心 SHA-256　<code>${core}</code><br>
插件桥 SHA-256　<code>${evidence.sha256['soil-plugins-1.20.1-0.1.5.jar']}</code><br>
兼容运行库 SHA-256　<code>${evidence.sha256['soil-runtime-1.20.1-0.1.5.jar']}</code><br>
发行包启动器 SHA-256　<code>${evidence.sha256['soil-server-setup.jar']}</code><br>本地测试安装器 SHA-256　<code>${installer}</code></footer>
</main>
</body>
</html>
`;
assert.ok(Buffer.byteLength(doc)<60_000);
return doc;
}

if(process.argv[1] && realpathSync(process.argv[1])===fileURLToPath(import.meta.url)) {
    const [action='--check',...extra]=process.argv.slice(2);
    assert.ok(!extra.length && ['--check','--write'].includes(action),'Use --check or --write');
    const report=file('plugin-bridge/common-results.json'),index=file('docs/results/v0.5.9/index.json');
    const target=file('docs/PLUGINS.html');
    const clients=file('docs/results/v0.5.9/clients.json');
    const source=readFileSync(report,'utf8'),core=readFileSync(index,'utf8'),load=readFileSync(clients,'utf8');
    const {verifyClientsReport}=await import('../plugin-bridge/test/concurrent-current.mjs');
    const {runs}=verifyClientsReport(JSON.parse(load),source);
    for(const script of ['tools/Results.mjs','plugin-bridge/test/common-report.mjs']) {
        const validation=spawnSync(process.execPath,[fileURLToPath(file(script)),'--check'],
            {cwd:root,encoding:'utf8',windowsHide:true});
        if(validation.error)throw validation.error;
        assert.equal(validation.status,0,validation.stderr || script+' failed validation');
    }
    assert.ok(source===readFileSync(report,'utf8')&&core===readFileSync(index,'utf8'),'Evidence changed during verification');
    assert.equal(load,readFileSync(clients,'utf8'),'Client evidence changed during verification');
    const doc=renderPluginReport(JSON.parse(source),JSON.parse(core),runs);
    if(action==='--write')writeFileSync(target,doc);
    else assert.equal(readFileSync(target,'utf8').replaceAll('\r\n','\n'),doc,'Regenerate docs/PLUGINS.html');
    console.log('PASS offline plugin report, verified core, registry reload, native inventory, common plugins and paired player loads');
}

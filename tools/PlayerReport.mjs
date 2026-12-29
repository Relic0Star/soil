// Render the same validated runs used by the offline proof. No browser dependencies.
import assert from 'node:assert/strict';
import {readFileSync,writeFileSync} from 'node:fs';
import {spawnSync} from 'node:child_process';
import {fileURLToPath} from 'node:url';

const file=key=>new URL('../'+key,import.meta.url);
const mode=process.argv[2]??'--check';
assert.ok(mode==='--check'||mode==='--write');
const verified=spawnSync(process.execPath,[fileURLToPath(file('plugin-bridge/test/concurrent-proof.mjs'))],
    {encoding:'utf8',windowsHide:true});
assert.equal(verified.status,0,verified.stderr||'Invalid player evidence');
const source=JSON.parse(readFileSync(file('plugin-bridge/test-results.json'),'utf8'));
const core=source.sha256['regionforge-1.20.1-'+source.regionForge+'.jar'];
assert.match(core,/^[a-f0-9]{64}$/);
function summary(r) {
    const long=r.health.at(-1).rows[1];
    return {
        users:r.count,connections:r.sessions,areas:r.areas,ticks:r.ticks,
        replies:r.commands.reduce((n,a)=>n+a.clients,0),positions:r.locationReplies,
        denies:r.locationDenials,jobChecks:r.count*(2+r.windows),
        crossings:r.movement?.confirmedCrossings,
        transferred:r.farm?.transferred.reduce((a,b)=>a+b,0),
        rows:r.health.map(({elapsed,rows:[h]})=>[h.tps,h.workP95,h.intervalMax,h.intervalOver100,elapsed]),
        tail:[long.samples,long.intervalMax,long.intervalOver100]
    };
}
function pack(runs,index) {
    const phases=runs.diagnosticPasses[index].stages;
    const bursts=runs.burstPasses.slice(index*4,index*4+4);
    return {
        series:[runs.farms,runs.walking,runs.concurrent].map(list=>summary(list[index])),
        shutdownMs:runs.shutdownFarms[index].quietStop.elapsedMs,
        phases:phases.map(({over100},j)=>over100-(phases[j-1]?.over100??0)),
        worst:phases.at(-1).maxMs,
        bursts:[0,1].map(rate=>{
            const trials=bursts.filter(r=>r.pacing.rate===rate);
            const rejoin=trials.flatMap(r=>r.joinBatches.slice(2).map(v=>v.readyMs)).sort((a,b)=>a-b);
            return {first:trials.map(r=>r.joinBatches[0].readyMs),median:(rejoin[3]+rejoin[4])/2,
                beforeSave:Math.max(...trials.map(r=>r.stages.at(-2).maxMs)),
                savePeaks:trials.filter(r=>r.stages.at(-1).maxMs>r.stages.at(-2).maxMs).length,
                peak:Math.max(...trials.map(r=>r.stages.at(-1).maxMs)),
                stalls:trials.reduce((n,r)=>n+r.stages.at(-1).over100,0)};
        })
    };
}
const data=[source.e5,source].map(host=>[pack(host,0),pack(host,1)]);

// Shared by the static first view and the interactive controls in the browser.
// All labels are constants. The evidence contributes verified numbers only.
function view(data,host,permissions,task,metric) {
    const group=data[host][permissions],run=group.series[task],rows=run.rows;
    const cpu=host===0?'E5-2666 v3':'i9-13980HX';
    const route=permissions===0?'Forge':'Bukkit';
    const scenario=['40 人移动和农场','40 人跨区块移动','24 人权限与通信'][task];
    const f=x=>x.toFixed(2);
    const num=x=>String(x).replace(/\B(?=(\d{3})+(?!\d))/g,',');
    const min=Math.min(...rows.map(v=>v[0])),peak=Math.max(...rows.map(v=>v[2]));
    const budget=Math.max(...rows.map(v=>v[1]));
    const stalls=rows.reduce((s,v)=>s+v[3],0);
    const measured=rows.length*100;
    const type=metric===0?'最长刻间隔':'工作耗时 P95';
    const series=rows.map(v=>v[metric===0?2:1]),top=Math.max(...series);
    const high=series.indexOf(top);
    const scale=top<=60?60:top<=100?100:Math.ceil(top/50)*50;
    const load=task===0?'另有 240 头启用 AI 的牛和 40 个漏斗。逐条核对了输入箱、漏斗和输出箱中的 12,800 件物品，其中 '+num(run.transferred)+' 件进入输出箱。':'';
    const clients=run.crossings?'每人往返移动 192 格，共确认 '+run.crossings+' 次跨区块移动。':'客户端在传送后原地查权和通信。';
    const note=task===2?'本组的最后一个长窗口还包含启动和进服阶段。':'本组的长窗口会滚动，较早的进服停顿可能已移出窗口。';
    const bars=rows.map(([tps,p95,longest,count,elapsed],i)=>{
        const position=100*series[i]/scale;
        const hot=i===high;
        return `<tr class="${hot?'peak':''}">
          <th scope="row">${String(i+1).padStart(2,'0')}</th>
          <td class="graphic"><div class="bar" aria-hidden="true">
           <i style="width:${position.toFixed(5)}%"></i><span style="left:${position.toFixed(5)}%"></span>
          </div></td><td class="value">${f(series[i])}</td><td>${f(tps)}</td>
          <td class="wide">${count}</td><td class="wide">${elapsed}</td>
        </tr>`;
    }).join('');
    const methods=['开服后','首批 6 人','第 7 至 12 人','第 13 至 18 人','第 19 至 24 人','集体传送','首批命令','变更权限','半数退出','第 1 批重连','第 2 批重连','再次发命令','退出与保存'];
    const labels=group.phases.map((n,i)=>n?methods[i]+' '+n+' 次':'').filter(Boolean);
    const rateRows=group.bursts.map((r,i)=>`<tr><th scope="row">${i?'每刻 1 个':'关闭'}</th>
        <td>${r.first.map(num).join(' / ')}</td><td>${num(r.median)}</td><td>${f(r.peak)}</td><td>${r.stalls}</td></tr>`).join('');
    const other=group.series.map((s,i)=>`<tr class="${i===task?'chosen':''}">
         <th scope="row">${['40 人和农场','40 人移动','24 人查权'][i]}</th>
         <td>${f(Math.min(...s.rows.map(w=>w[0])))}</td>
         <td>${f(Math.max(...s.rows.map(w=>w[1])))}</td>
         <td>${f(Math.max(...s.rows.map(w=>w[2])))}</td>
         <td>${s.rows.reduce((v,w)=>v+w[3],0)}</td></tr>`).join('');
    return `<div class="intro">
       <div><p class="eyebrow">${cpu}　/　LuckPerms ${route}</p>
       <h1>${scenario}</h1>
       <p>${run.users} 个客户端分布在 ${run.areas} 处。${clients}${load}</p></div>
       <div class="hero"><strong>${f(min)}</strong> <b>TPS</b><span>${rows.length} 个百刻窗口中的最低值</span></div>
     </div>
     <figure data-picture aria-labelledby="chart-title" style="--ratio:${(50/scale).toFixed(8)}">
       <figcaption><div><h2 id="chart-title">${type}在第 ${high+1} 窗达到峰值 <span class="unit">${f(top)} 毫秒</span></h2>
       <p>共抽取 ${num(measured)} 刻，${stalls===0?'没有超过 100 毫秒的间隔':'有 '+stalls+' 次间隔超过 100 毫秒'}。竖虚线标出 20 TPS 对应的 50 毫秒。</p></div>
       <small>每窗 100 刻　·　先后顺序</small></figcaption>
       <table class="plot" aria-label="${type}和每窗的实际 TPS">
       <thead><tr><th>窗</th><th class="axis" scope="col"><div class="scale"><span>0</span><span>${scale} 毫秒</span></div></th>
       <th>毫秒</th><th>TPS</th><th class="wide">超 100 毫秒</th><th class="wide">经过刻数</th></tr></thead>
       <tbody>${bars}</tbody></table>
       <p class="foot">测量阶段经过 ${num(run.ticks)} 刻。取样窗口互不重叠。各窗工作耗时 P95 最高 ${f(budget)} 毫秒，最长刻间隔 ${f(peak)} 毫秒。</p>
     </figure>
     <div class="blocks">
       <section><h2>同一权限方案下的三种负载</h2><p>前三列数字分别汇总各窗口中的最低 TPS、最高工作耗时 P95 和最长刻间隔。最后一列合计超过 100 毫秒的次数。</p>
       <div class="fit"><table class="lookup"><thead><tr><th>场景</th><th>最低<br>TPS</th><th>P95<br>毫秒</th><th>最长间隔<br>毫秒</th><th>超 100 毫秒<br>次数</th></tr></thead><tbody>${other}</tbody></table></div>
       <p class="foot">当前场景共 ${run.connections} 次登录，收到 ${num(run.replies)} 条命令回复。${run.positions} 次坐标请求中 ${run.denies} 次按预期拒绝。另核对了 ${num(run.jobChecks)} 次后台查权的批次结果。</p></section>
       <section><h2>进服期间有多慢</h2>
       <p>另开一个世界，每批进入 6 人，直至 24 人在线。进服到保存期间最长刻间隔为 <b>${f(group.worst)} 毫秒</b>。</p>
       <p class="signal">${labels.length?'超过 100 毫秒的间隔出现在以下阶段。'+labels.join('，')+'。':'各阶段均未出现超过 100 毫秒的间隔。'}</p>
       <p class="foot">上图对应测试的最后 ${num(run.tail[0])} 刻，最长间隔为 ${f(run.tail[1])} 毫秒，${run.tail[2]} 次超过 100 毫秒。${note}</p></section>
     </div>
     <section class="batch"><h2>24 人同时发起连接时，分批有帮助吗？</h2>
       <p>以下对照另启 4 个进程，每种配置各测 2 次。每个进程依次完成 24 人登录、12 人重连、4 次全员重连，共 132 次登录。表内时间单位为毫秒。</p>
       <div class="fit"><table class="lookup"><thead><tr><th>附加等待</th><th>首批就绪<br>两次读数</th><th>全员重连<br>中位数</th><th>全程最长<br>刻间隔</th><th>超 100 毫秒<br>合计次数</th></tr></thead><tbody>${rateRows}</tbody></table></div>
       <p class="signal">在最后一次全员离服和强制保存之前，关闭分批时的最长刻间隔为 ${f(group.bursts[0].beforeSave)} 毫秒，每刻 1 个时为 ${f(group.bursts[1].beforeSave)} 毫秒。最后离服和保存阶段有 ${group.bursts[0].savePeaks+group.bursts[1].savePeaks} 轮刷新了全程最长间隔。</p>
       <p class="foot">就绪时间从发起连接算到整批客户端收到位置、区块、进服消息及权限结果。重连中位数来自两次试验的 8 批数据。最长间隔覆盖各自两次试验，包括传送和退出保存。每组只有两次，不能据此断定某个设置普遍更快。</p>
     </section>
     <section class="batch"><h2>最后一批玩家退出后</h2>
       <p>另开带 SoilQuietStop 的测试服，重复 40 人农场负载。玩家退完并保存后，控制台发出请求，等待 ${num(group.shutdownMs)} 毫秒后插件派发了一次普通关服。进程正常退出，日志未见权限线程超时。这段等待不计入 TPS 采样。</p>
       ${host===0&&permissions===0?'<p class="signal">E5 首次使用 Forge 版 LuckPerms 跑农场时，直接关服在保存后 60 秒报告了工作线程超时。虽然服务端退出码为 0，该次仍记为失败，未并入上图。空服等待可以给待处理任务留时间，无法保证消除所有超时。</p>':''}
     </section>`;
}

const style=`
:root{--bg:#f6f6f1;--paper:#fff;--ink:#192c2a;--dim:#566965;--rule:#d6ded7;--light:#e9ede7;--accent:#016d58;--wash:#ddf0e9;--alert:#963d24;--m-state:140ms;--m-ease:ease-out}
*{box-sizing:border-box}
body{margin:0;background:var(--bg);color:var(--ink);font:15px/1.7 system-ui,"Microsoft YaHei","PingFang SC",sans-serif;font-variant-numeric:tabular-nums}
main{width:min(1136px,92%);margin:auto;padding-bottom:52px}
header,.intro,figcaption,.scale,.head{display:flex;align-items:center;justify-content:space-between;gap:24px}
header{padding:28px 0 19px;border-bottom:2px solid var(--ink)}
.brand{font-size:23px;font-weight:820;letter-spacing:-.6px;display:flex;align-items:center;gap:11px}
.brand i{display:inline-block;width:25px;height:24px;transform:skew(-14deg);background:linear-gradient(to bottom,var(--accent) 0 23%,transparent 23% 37%,var(--accent) 37% 61%,transparent 61% 75%,var(--accent) 75%)}
header span,small,.eyebrow,.foot,.closing,footer{font-size:13px;color:var(--dim)}
nav{display:grid;grid-template-columns:1fr 1.05fr 1.13fr 1fr;gap:18px;padding:20px 0}
label{display:flex;flex-direction:column;gap:6px;font-size:13px;color:var(--dim);font-weight:580;min-width:0}
select{min-width:0;max-width:100%;background:var(--paper);color:var(--ink);border-radius:5px;border:1px solid #becbc3;padding:10px 12px;font:inherit;font-weight:600;font-size:15px;height:44px;cursor:pointer;transition:border-color var(--m-state) var(--m-ease)}
select:hover{border-color:var(--accent)}
select:focus-visible,summary:focus-visible{outline:3px solid var(--accent);outline-offset:3px}
p,h1,h2,figure{margin:0}
p{color:var(--dim)}
h1{font-size:clamp(32px,4.1vw,50px);font-weight:730;line-height:1.14;letter-spacing:-.025em;margin:8px 0 15px}
.unit{white-space:nowrap}
h2{font-size:21px;text-wrap:balance;font-weight:690;line-height:1.4;letter-spacing:-.015em;margin-bottom:8px}
.intro{padding:24px 0 35px;align-items:flex-end}
.intro>div:first-child{max-width:670px}
.intro p,.foot{text-wrap:pretty}
.eyebrow{font-weight:700;color:var(--accent);letter-spacing:.04em}
.hero{white-space:nowrap;text-align:right;flex:none;padding-bottom:2px;color:var(--accent)}
.hero strong{font-size:clamp(62px,7vw,94px);line-height:1;font-weight:650;letter-spacing:-.065em}
.hero b{font:600 21px/1.1 system-ui;letter-spacing:.015em}
.hero span{display:block;font-size:14px;color:var(--dim);margin-top:9px}
figure{background:var(--paper);border:1px solid var(--rule);padding:27px 31px 22px;border-radius:7px}
figcaption{align-items:flex-start;margin-bottom:23px}
figcaption small{white-space:nowrap}
table{border-collapse:collapse;width:100%;font-size:14px;line-height:1.4;text-align:right}
th,td{padding:8px 6px;font-weight:490;vertical-align:middle}
th:first-child{text-align:left}
thead th{font-size:12px;color:var(--dim);font-weight:570}
.plot{table-layout:fixed}
.plot th:first-child{width:44px}
.plot th:nth-child(3),.plot th:nth-child(4){width:70px}
.plot th:nth-child(5){width:104px}
.plot th:nth-child(6){width:82px}
.plot th,.plot td{padding-top:5px;padding-bottom:5px}
.plot thead th{padding-bottom:10px;border-bottom:1px solid var(--light)}
.plot tbody tr{height:30px}
.plot tbody th{color:var(--dim);font-size:13px}
.plot .graphic{position:relative}
.scale{gap:0;font-weight:510}
.bar{height:100%;width:100%;position:relative;display:flex;align-items:center}
.bar:before{content:"";height:1px;position:absolute;width:100%;left:0;background:#e5e9e5}
.graphic:after{content:"";position:absolute;inset:0 auto 0 calc(6px + (100% - 12px) * var(--ratio));border-left:1px dashed #9baaa3}
.bar i{position:relative;height:3px;background:#8c9d98}
.bar span{position:absolute;width:7px;height:7px;border-radius:50%;background:#66847c;transform:translateX(-50%);z-index:1}
.peak .bar i{height:8px;background:linear-gradient(90deg,#abd6c7,var(--accent))}
.peak .bar span{background:var(--accent);width:11px;height:11px}
.peak td.value,.peak th:first-child{font-weight:760;color:var(--accent)}
.plot td.value{font-weight:650}
.foot{margin-top:16px}
figure .foot{padding-top:13px;border-top:1px solid var(--light)}
.blocks{display:grid;grid-template-columns:1.15fr 1fr;gap:50px;padding-top:35px}
section{border-top:1px solid var(--ink);padding-top:21px;min-width:0}
section>p{margin:7px 0}
section p:last-child{margin-bottom:0}
section p b{color:var(--ink)}
.signal{color:var(--ink);background:#e8ede5;padding:14px 18px;margin:18px 0;border-left:3px solid var(--accent);font-size:14px}
.lookup{margin-top:17px}
.lookup th,.lookup td{border-bottom:1px solid var(--rule);padding:11px 8px}
.lookup th:first-child{font-weight:640}
.chosen{background:var(--wash);color:#154e40}
.chosen td{font-weight:630}
.batch{margin-top:34px}
.closing{padding-top:22px;border-top:1px solid var(--rule);margin-top:32px}
.closing p{margin:6px 0}
.closing strong{color:var(--ink)}
footer{border-top:1px solid var(--rule);margin-top:21px;padding-top:14px;overflow-wrap:anywhere}
noscript p{padding:12px 0}
@media(max-width:850px){
 nav{grid-template-columns:repeat(2,minmax(0,1fr));gap:10px 15px}
 .blocks{grid-template-columns:1fr;gap:28px}
 .intro{align-items:flex-start;flex-direction:column;gap:18px}
 .hero{text-align:left}.hero span{display:inline-block;margin:0 0 0 13px}
 .wide,figcaption small{display:none}
 .intro>div:first-child{max-width:none}
 figure{padding:22px}
}
@media(max-width:540px){
 main{width:calc(100% - 32px);padding-bottom:32px}
 header{padding:18px 0 14px;gap:10px;align-items:center}
 header span{font-size:11px;line-height:1.6;text-align:right;max-width:155px}
 .brand{gap:9px;font-size:19px;white-space:nowrap}
 .brand i{width:18px;height:18px}
 nav{gap:9px 10px;padding:16px 0}
 select{font-size:14px;height:43px;padding:7px 8px}label{gap:3px;font-size:12px}
 .intro{padding:14px 0 22px;gap:14px}
 h1{font-size:30px;margin:6px 0 10px}
 h2{font-size:18px}
 .hero strong{font-size:60px}
 .hero b{font-size:16px}
 .hero span{font-size:12px;display:block;margin:8px 0 0}
 p{font-size:14px}
 .foot, .closing p,footer{font-size:12px}
 figure{padding:19px 13px 14px}
 figcaption{margin-bottom:13px}
 .plot th:first-child{width:25px}
 .plot th:nth-child(3){width:60px}.plot th:nth-child(4){width:49px}
 table{font-size:13px}
 .plot th,.plot td{padding-right:3px;padding-left:3px}
 .graphic:after{left:calc(3px + (100% - 6px) * var(--ratio))}
 .plot tbody tr{height:27px}
 .blocks{padding-top:28px}
 .lookup,.lookup thead th{font-size:11.5px}
 .lookup th,.lookup td{padding:9px 3px}
 .lookup thead th{line-height:1.4}
 .lookup th:first-child{max-width:75px}
 .signal{padding:11px 14px}
 .batch{margin-top:29px}
}
@media(max-width:355px){.lookup,.lookup thead th{font-size:10px}.lookup th:first-child{max-width:56px}.brand{font-size:17px}}
@media(prefers-reduced-motion:reduce){*{--m-state:0s}}
@media print{body,main{background:white;width:100%;font-size:11pt}nav{display:none}section,figure{break-inside:avoid}*{print-color-adjust:exact}}
`;

const dataset=JSON.stringify(data).replaceAll('<','\\u003c');
const doc=`<!doctype html>
<html lang="zh-CN"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<meta name="color-scheme" content="light"><meta name="regionforge-sha256" content="${core}">
<title>Soil 0.5.7 · 玩家负载与进服测试</title><style>${style}</style></head>
<body><main>
<header><div class="brand"><i aria-hidden="true"></i> Soil <span>／</span> 玩家负载</div>
<span>核心 0.5.7　·　兼容层 0.1.1<br> Minecraft 1.20.1　·　Forge 47.4.32</span></header>
<nav aria-label="选择测试">
<label>处理器<select id="host"><option>Xeon E5-2666 v3</option><option>Core i9-13980HX</option></select></label>
<label>权限处理器<select id="route"><option>LuckPerms Forge</option><option>LuckPerms Bukkit</option></select></label>
<label>测试场景<select id="task"><option>40 人移动和农场</option><option>40 人跨区块移动</option><option>24 人权限与通信</option></select></label>
<label>图中显示<select id="metric"><option>最长刻间隔</option><option>工作耗时 P95</option></select></label>
</nav>
<noscript><p>当前显示 E5、Forge 版权限与 40 人农场测试。切换其他组合需要 JavaScript。</p></noscript>
<div id="report" aria-live="polite" aria-atomic="true">${view(data,0,0,0,0)}</div>
<div class="closing">
<p><strong>测试环境</strong>　两台主机均用 Java 17，JVM 设置 ActiveProcessorCount 为 6，堆上限 2,800 MiB。E5 所在 Linux 主机提供 20 个逻辑处理器，另有 Java 进程运行。i9 使用 Windows。每次重启新建独立存档，每组只装一种 LuckPerms。</p>
<p><strong>场景边界</strong>　回环连接，平坦世界，视距和模拟距离均为 4。40 人分成 10 组，24 人分成 6 组。相邻组相距 320 格，移动仅在已加载区域往返。没有持续生成新地形、真实公网延迟、模组客户端或复杂机器网络。测试无意给出生产服人数上限。</p>
<p><strong>如何阅读</strong>　20 TPS 表示该窗口的平均速度达到目标。一次较长的停顿可能被后续追赶掩盖。图中的每个窗口为最近 100 刻，两个窗口的结束点之间至少间隔 105 刻。图上没有覆盖的刻不参与短窗口统计。表格中的进服对照独立采集。</p>
</div>
<footer>可在完整源码目录执行 <code>node tools/PlayerReport.mjs --check</code> 复核。原始汇总位于 <code>plugin-bridge/test-results.json</code>。
<br>核心 SHA-256　<code>${core}</code></footer>
</main>
<script>
const data=${dataset};
${view.toString()}
const choices=['host','route','task','metric'].map(id=>document.getElementById(id));
function update(){
    document.getElementById('report').innerHTML=view(data,...choices.map(el=>el.selectedIndex));
}
for(const choice of choices)choice.addEventListener('change',update);
window.addEventListener('pageshow',update);
</script></body></html>
`;
const target=file('docs/PLAYERS.html');
assert.ok(Buffer.byteLength(doc)<60000);
if(mode==='--write')writeFileSync(target,doc);
else assert.equal(readFileSync(target,'utf8').replaceAll('\r\n','\n'),doc,'Regenerate docs/PLAYERS.html');
for(const machine of [0,1])for(const permission of [0,1])for(const task of [0,1,2])for(const metric of [0,1]) {
    const content=view(data,machine,permission,task,metric);
    assert.ok(!/NaN|undefined|Infinity/.test(content));
    const rows=data[machine][permission].series[task].rows;
    assert.equal((content.match(/class="graphic"/g)||[]).length,rows.length);
    assert.equal((content.match(/class="peak"/g)||[]).length,1);
    assert.ok(content.includes('最后一批玩家退出后'));
    assert.equal(content.includes('该次仍记为失败'),machine===0&&permission===0);
    assert.ok(content.includes(Math.min(...rows.map(x=>x[0])).toFixed(2)+'</strong>'));
    assert.deepEqual([...content.matchAll(/<td class="value">([0-9.]+)<\/td>/g)].map(m=>m[1]),
        rows.map(r=>r[metric===0?2:1].toFixed(2)));
}
console.log('PASS 24 combinations in docs/PLAYERS.html, verified both machines and all displayed window values');

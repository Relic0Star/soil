// Generated from verified rows by TravelResults. One self-contained file, no
// scripts or web fonts. Native radio controls and details work from a file URL.
import assert from 'node:assert/strict';

const fmt=(v,places=2)=>v.toFixed(places);
const int=n=>String(n).replace(/\B(?=(\d{3})+(?!\d))/g,',');
const peak=v=>fmt(v);
const stage=(t,key)=>t.stages.find(x=>x.name===key);
const ms=(t,key)=>stage(t,key)?.intervalMax;
const dur=(t,key)=>stage(t,key)?.elapsedMs;
const max=(rows,f)=>Math.max(...rows.map(f));
const sum=(rows,f)=>rows.reduce((n,row)=>n+f(row),0);
const phase=(t,key)=>ms(t,key)==null?'—':peak(ms(t,key));
const name=t=>t.mode==='off'?'关闭引擎 · 直接传送':t.route==='prepare'?'自动并行 · 提前准备':'自动并行 · 直接传送';
function table(title,head,rows,kind=''){
    assert.ok(rows.every(row=>row.length===head.length));
    return `<div class="scroll ${kind}" role="region" aria-label="${title}" tabindex="0">
    <table><caption>${title}</caption><thead><tr>${head.map(s=>'<th scope="col">'+s+'</th>').join('')}</tr></thead>
    <tbody>${rows.map(([first,...cells])=>`<tr><th scope="row">${first}</th>${cells.map(v=>'<td>'+v+'</td>').join('')}</tr>`).join('\n')}</tbody></table></div>`;
}
function strip(label,t,scale){
    const rows=t.intervals,n=rows.length,w=960/n;
    const bar=rows.map((v,i)=>{
        const h=80*v[7]/scale;
        return `<rect x="${fmt(i*w)}" y="${fmt(80-h)}" width="${fmt(w*.82)}" height="${fmt(h)}" class="${v[9]?'late':'ok'}"><title>窗口 ${i+1} · ${peak(v[7])} ms</title></rect>`;
    }).join('');
    const y=fmt(80-8000/scale);
    const ticks=rows.map((v,i)=>v[9]?i+1:0).filter(Boolean);
    const note=ticks.length?'超过 100 ms 的窗口为第 '+ticks.join('、')+' 个':'没有超过 100 ms 的间隔';
    return `<figure><figcaption>${label} <span>${note} · 峰值 ${peak(t.summary.maxInterval)} ms</span></figcaption>
    <svg viewBox="0 0 960 80" preserveAspectRatio="none" role="img" aria-label="${label}的 ${n} 个窗口，${note}"><g>${bar}</g><path d="M0 ${y}H960" stroke="currentColor" stroke-width="1" stroke-dasharray="4 4" vector-effect="non-scaling-stroke"/></svg></figure>`;
}
function details(label,t){
    const rows=t.intervals.map(([end,n,tps,interval,work,p95,high,delay,over50,over100,jvm,main,region,ip95],i)=>
        [i+1,int(end),n,fmt(tps),fmt(work),fmt(p95),fmt(high),fmt(interval),fmt(ip95),fmt(delay),over50,over100,fmt(jvm,3),fmt(main,3),fmt(region,3)]);
    const title=label+' · '+rows.length+' 个窗口';
    return `<details><summary>${title}</summary>
    <p>${t.coverage==='continuous'?'结束刻为世界时间，相邻窗口连续。':'结束刻为相对采样起点的偏移量。只计每次采样前的 100 刻。'} 耗时单位为 ms，线程占用单位为逻辑核。</p>
    ${table(title,['窗口','结束刻','样本数','TPS','工作均值','工作 P95','工作峰值','间隔均值','间隔 P95','间隔峰值','工作 &gt;50','间隔 &gt;100','JVM','主线程','区域线程'],rows,'raw')}</details>`;
}
function section(id,source){
    const trials=source.slice().sort((x,y)=>Number(x.route==='prepare')-Number(y.route==='prepare') ||
        Number(x.mode==='off')-Number(y.mode==='off'));
    const labels=trials.map((row,i)=>name(row)+(row.players===40?' '+(i%3+1):''));
    const [first,control]=trials;
    const exact=first.coverage==='continuous';
    const scale=Math.ceil(Math.max(110,max(trials,t=>t.summary.maxInterval))/20)*20;
    const summary=trials.map((t,i)=>{
        const s=t.summary;
        return [labels[i],fmt(s.mspt,3),peak(s.maxInterval),s.over100,fmt(s.minTps),fmt(s.highestP95),int(s.ticks),fmt(s.jvmCores,3),fmt(s.mainCores,3),fmt(s.regionCores,3)];
    });
    const landings=trials.map((t,i)=>[labels[i],phase(t,'arrived'),phase(t,'settled'),dur(t,'ready')?fmt(dur(t,'ready')/1000,3):'—',
        phase(t,'ready'),phase(t,'released'),phase(t,'steady'),fmt(t.flushMs/1000,3)]);
    const p=first.players;
    const minTps=fmt(Math.min(...trials.map(t=>t.summary.minTps)));
    const duration=exact?Math.round(first.summary.durationMs/1000):0;
    const prefix=exact?'每轮连续记录约 '+Math.floor(duration/60)+' 分 '+duration%60+' 秒，':'';
    const notice=exact && trials.every(t=>t.summary.over100===first.summary.over100)
        ?'各轮均有 '+first.summary.over100+' 次间隔超过 100 毫秒。'
        :exact?'每轮长间隔次数见下表。':'短测窗口之间可能漏掉长刻。';
    const note=prefix+'各窗口最低为 <strong>'+minTps+' TPS</strong>。'+notice+(p===60?
        `直接传送的两轮中，自动并行的平均工作时间比关闭引擎低 <strong>${fmt((1-first.summary.mspt/control.summary.mspt)*100,1)}%</strong>。`:
        '每种路线各重复三次，每轮采样 4 或 6 个窗口，每个窗口取最近 100 刻。');
    const {cows,chains,items}=first.audit;
    return `<section class="panel" id="p-${id}" aria-labelledby="l-${id}">
    <h2>稳定活动时的工作时间</h2><p>${note}</p><p class="hint">表格可横向滚动，首列固定。</p>
    ${table('稳定活动期间的窗口统计',['模式和路线','每刻工作 / ms','最长间隔 / ms','间隔 &gt;100 ms','最低 TPS','最高 P95 / ms','完整间隔','JVM 核数','主线程','区域线程'],summary)}
    <p class="note">共 ${trials.length} 轮，${int(sum(trials,t=>t.positions))} 次服务端位置核对。每轮停服后核对 ${cows} 头牛、${chains} 条运输链和 ${int(items)} 件铁锭。</p>
    <h2>集中传送时会停多久</h2>
    <p>提前准备会把一部分加载工作移到传送前。毫秒列为各阶段最长开刻间隔，秒列为完整用时。未测阶段用横线表示。</p>
    ${table('分阶段最长开刻间隔及整段用时',['模式和路线','传送 / ms','抵达后 / ms','准备用时 / 秒','准备峰值 / ms','撤票 / ms','布置农场 / ms','强制存盘 / 秒'],landings)}
    <p class="note">强制存盘在所有客户端退出后执行。批量命令布置农场的耗时单独统计。以上各阶段均不计入稳定活动。</p>
    <h2>长间隔出现在哪些窗口</h2>
    <p>每根柱表示一个窗口的最长开刻间隔。纵轴统一为 0 至 ${scale} ms，虚线为 100 ms，超过时用深橙色标出。${exact?'每行依次展示全部 120 个连续窗口。':'各行按自身采样顺序排列，横向只表示先后。'}</p>
    ${trials.map((t,i)=>strip(labels[i],t,scale)).join('\n')}
    <h2>逐窗口数据</h2>
    ${trials.map((t,i)=>details(labels[i],t)).join('\n')}
    </section>`;
}

export function renderTravel(result){
    const {version,trials}=result;
    assert.match(version,/^\d+\.\d+\.\d+$/);
    const groups=[
        ['long','60 人长测',trials.filter(t=>t.windows===120)],
        ['short','60 人短测',trials.filter(t=>t.players===60&&t.windows!==120)],
        ['repeat','40 人复测',trials.filter(t=>t.players===40)]
    ];
    assert.deepEqual(groups.map(g=>g[2].length),[3,3,6]);
    const tabs=groups.map(([id,name],i)=>`<input name="scope" type="radio" id="${id}" aria-controls="p-${id}"${i?'':' checked'}><label id="l-${id}" for="${id}">${name}</label>`).join('\n');
    const sections=groups.map(([id,,data])=>section(id,data)).join('\n');
    return `<!doctype html>
<html lang="zh-CN">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<meta http-equiv="Content-Security-Policy" content="default-src 'none'; style-src 'unsafe-inline'; base-uri 'none'; form-action 'none'">
<title>Soil ${version} · E5 多人负载实测</title>
<style>
:root{color-scheme:light;--ink:#142f32;--dim:#496164;--accent:#006858;--line:#cad9d5;--shade:#edf5f2;--alert:#ad3c15}
*{box-sizing:border-box}
body{margin:0;color:var(--ink);background:#fff;font:16px/1.65 system-ui,"Microsoft YaHei",sans-serif;font-variant-numeric:tabular-nums}
main{max-width:1240px;margin:auto;padding:clamp(20px,4vw,52px) clamp(14px,3.4vw,44px)}
header{display:grid;grid-template-columns:auto 1fr;gap:.35rem 2rem;align-items:baseline}
h1,h2,p,figure{margin:0}
h1{font-size:clamp(1.8rem,3vw,2.55rem);letter-spacing:-.02em;line-height:1.3}
h2{font-size:clamp(1.23rem,2vw,1.5rem);line-height:1.4;margin:2.1rem 0 .42rem}
header span{justify-self:end;color:var(--dim)}
header p{grid-column:1/-1;color:var(--dim);max-width:none}
fieldset{margin:1.4rem 0 0;padding:0;border:0;min-width:0}
legend,caption,input{position:absolute;width:1px;height:1px;overflow:hidden;padding:0;clip-path:inset(50%);margin:0;white-space:nowrap}
label{display:inline-block;cursor:pointer;padding:10px clamp(9px,1.7vw,23px);background:#f0f4f3;min-height:44px;color:#324c50;font-weight:600}
label:hover{background:#dfece8}input:checked+label{background:var(--accent);color:#fff}
input:focus-visible+label,:focus-visible{outline:3px solid #146fb5;outline-offset:3px}
.panel{display:none;min-width:0}.hint{display:none}
@media(max-width:1090px){.hint{display:block;font-size:.875rem;color:var(--dim);margin-top:.6rem}}
#long:checked~#p-long,#short:checked~#p-short,#repeat:checked~#p-repeat{display:block}
strong{color:var(--accent)}p{max-width:88ch}
.scroll{max-width:100%;overflow:auto;margin-top:.95rem;scrollbar-color:#91aea7 #f2f6f4}
table{width:100%;border-collapse:separate;border-spacing:0;white-space:nowrap;font-size:15px;text-align:right}
th,td{padding:.69rem .6rem;border-bottom:1px solid var(--line);background:#fff}
thead th{font-weight:600;font-size:14px;color:#365956;background:var(--shade)}
th:first-child{position:sticky;left:0;text-align:left;box-shadow:1px 0 var(--line);z-index:1}
tbody th{font-weight:600}tbody td:nth-child(2),tbody td:nth-child(3){font-weight:650}
tr:hover>*,tr:focus-within>*{background:#eef7f6}
.note,footer,details p,figcaption span{font-size:.91rem;color:var(--dim)}.note{margin-top:.58rem}
figure{margin-top:1.35rem}figcaption{font-weight:600;display:flex;justify-content:space-between;flex-wrap:wrap;gap:0 1rem}
figcaption span{font-weight:400}
svg{display:block;width:100%;height:80px;margin-top:5px;color:var(--alert);background:#f5f8f7}
.ok{fill:#388278}.late{fill:var(--alert)}
details{border-bottom:1px solid var(--line)}summary{cursor:pointer;padding:.85rem .1rem;color:var(--accent);font-weight:600}
details p{margin:.1rem 0 .6rem}.raw{max-height:28rem;margin:0 0 1rem}
.raw thead th{position:sticky;top:0;z-index:2}.raw thead th:first-child{z-index:3}
.raw td{font-weight:400!important}
footer{padding-top:1.6rem}footer p+p{margin-top:.45rem}
@media(max-width:670px){header{display:block}header span{justify-self:auto}header span{display:block;margin:.55rem 0 .25rem}
label{padding:10px 8px;font-size:.93rem}
th,td{padding:.65rem .52rem}table,thead th{font-size:.88rem}
th:first-child{min-width:5rem;max-width:7.6rem;white-space:normal;line-height:1.4}
tbody th:first-child{font-weight:550}h2{margin-top:1.65rem}figcaption span{width:100%}
.scroll:not(.raw) th:first-child{width:6.1rem;min-width:6.1rem;max-width:6.1rem}
}
@media print{main{padding:0;max-width:none}.panel{display:block}details,label,legend{display:none}
.panel:before{display:block;margin-top:1rem;font-size:18pt;font-weight:bold}
#p-long:before{content:"60 人长测"}#p-short:before{content:"60 人短测"}#p-repeat:before{content:"40 人复测"}
.scroll{overflow:visible}table,thead th{font-size:8pt;white-space:normal}th,td{padding:3pt}
th:first-child{position:static}figure,table{break-inside:avoid}.panel+.panel{break-before:page}}
</style>
</head>
<body><main>
<header><h1>E5 多人负载实测</h1><span>Soil ${version} · Minecraft 1.20.1 · Forge 47.4.32</span>
<p>同一主世界，4 人一组，相距 320 格。模拟客户端通过本机回环连接。超平坦世界，视距和模拟距离均为 4，未加其他模组或插件。</p></header>
<fieldset><legend>选择玩家数量和测试长度</legend>
${tabs}
${sections}
</fieldset>
<footer><p>Xeon E5-2666 v3 · 20 个可见逻辑核 · 区域工作线程上限 8 · Java 17 · 堆上限 4 GiB</p>
<p>“关闭引擎”使用同一个 Soil 核心并执行 regionforge off。工作时间为 Forge 开始、结束事件之间的时长。开刻间隔还包含排队和等待。最高 P95 取各窗口工作时间 P95 的最大值。</p>
<p>JVM 平均核数已包含主线程和区域线程。数据只代表这些场景，不能据此推算公网、普通地形跑图或整合包的玩家容量。</p></footer>
</main></body></html>
`;
}

// Static, offline HTML with native form controls. No scripts, external fonts
// or network requests. Never interpolate anything from a raw game log.
import assert from 'node:assert/strict';
import fs from 'node:fs';
import {atSave,tps,profiles,verifyField,stability} from './field-model.mjs';

const f=(v,n=2)=>v.toFixed(n);
const int=n=>String(n).replace(/\B(?=(\d{3})+(?!\d))/g,',');
const row=(s,b=false)=>`<tr>${s.map((v,i)=>b?'<th scope="col">'+v+'</th>':i?'<td>'+v+'</td>':'<th scope="row">'+v+'</th>').join('')}</tr>`;
function table(title,columns,values){
    assert.ok(values.every(v=>v.length===columns.length));
    return `<div class="scroll" role="region" aria-label="${title}" tabindex="0"><table><caption>${title}</caption>
    <thead>${row(columns,true)}</thead><tbody>${values.map(v=>row(v)).join('\n')}</tbody></table></div>`;
}
const settled=t=>t.stages.find(s=>s.name==='settled').intervalMax;
const total=(a,fn)=>a.reduce((sum,n)=>sum+fn(n),0);
const median=a=>a.toSorted((x,y)=>x-y)[Math.floor(a.length/2)];
const size=(v,unit)=>`${v}<small>${unit}</small>`;
const speeds=t=>[f(tps(t)),f(t.summary.minTps),f(t.summary.mspt),f(t.summary.maxInterval),int(t.summary.over100)];
const headers=['平均 TPS','最低窗口 TPS','平均 MSPT','最长间隔 / ms','超过 100 ms'];
const title={base:'0.5.8 对照',a:'单一方块编码',d:'落地区块短时保留',e:'分区并行写盘',
    f:'随机刻位置索引',g:'跳过无回调切片',h:'分批存档',i:'索引局部更新',j:'0.5.9'};
function tag(t,i){
    const {build,label}=profiles[i];
    if(t.mode==='off')return '运行时关闭';
    if(label.includes('-nohold-'))return '关闭落地保留';
    if(label.includes('-normal-'))return '关闭单一方块编码';
    if(label.includes('-serial-'))return '关闭并行写盘';
    return title[build];
}
const highlight=v=>`<strong>${v}</strong>`;
function chart(t,scale,name){
    const w=962,left=59,first=t.firstTick,last=t.intervals.at(-1)[0];
    const x=k=>left+w*(k-first)/(last-first);
    const yt=v=>32+79*(20-v)/(20-scale.lower),yp=v=>274-104*v/scale.upper;
    const ticks=[6000,12000];
    const yGrid=[[20,yt(20)],[scale.lower,yt(scale.lower)],[0,yp(0)],[100,yp(100)],[scale.upper,yp(scale.upper)]];
    const horizon=yGrid.map(([v,y])=>`<path class="${v===100?'threshold':'grid'}" d="M${left} ${f(y)}h${w}"/><text x="48" text-anchor="end" y="${f(y+5)}">${v}</text>`).join('');
    const dates=ticks.map(k=>`<path class="save" d="M${f(x(k))} 25V274"/><text class="note" text-anchor="middle" x="${f(x(k))}" y="15">${int(k)} 刻</text>`).join('');
    let rates='',bars='';
    for(const [i,r] of t.intervals.entries()){
        const [end,n,rate,,,,,peak,,late]=r,x0=x(end-n),x1=x(end);
        rates+=(i?'L':'M')+f((x0+x1)/2)+' '+f(yt(rate));
        bars+=`<rect class="${late?'late':'normal'}" x="${f(x0+.6)}" width="${f(x1-x0-1.2)}" y="${f(yp(peak))}" height="${f(274-yp(peak))}"><title>窗口 ${i+1} · ${f(rate)} TPS · 最长 ${f(peak)} ms · 超过 100 ms 共 ${late} 次</title></rect>`;
    }
    return `<svg viewBox="0 0 1040 304" role="img" aria-label="${name}，每个窗口的 TPS 和最长间隔。最低 ${f(t.summary.minTps)} TPS，最长 ${f(t.summary.maxInterval)} 毫秒。" xmlns="http://www.w3.org/2000/svg">
    <text class="unit" x="0" y="15">TPS</text><text class="unit" x="0" y="152">毫秒</text>
    ${horizon}${dates}<path class="rates" d="${rates}"/>${bars}
    <text x="${left}" y="298">第 1 窗口</text><text text-anchor="middle" x="${f(x(t.intervals[59][0]))}" y="298">第 60 窗口</text><text text-anchor="end" x="${w+left}" y="298">第 120 窗口</text></svg>`;
}
function panel(t,name,k,scale){
    const s=t.summary,g=t.storage.regions,w=t.storage.writing,save=t.storage.autosave;
    const data=[['平均 TPS',f(tps(t))],['每刻工作时间',size(f(s.mspt),'ms')],['最低窗口 TPS',f(s.minTps)],
        ['最长开刻间隔',size(f(s.maxInterval),'ms')],['间隔超过 100 ms',size(s.over100,'次')]];
    const entries=t.intervals.map(([end,n,rate,avg,work,p95,high,peak,over50,over100,jvm,main,region,ip95],i)=>
        [i+1,int(end),n,f(rate),f(work),f(p95),f(high),f(avg),f(ip95),f(peak),over50,over100,f(jvm,3),f(main,3),f(region,3)]);
    return `<section id="p${k}" class="panel" aria-labelledby="l${k}">
    <h3>${name}</h3><dl class="figures">${data.map(([a,b])=>`<div><dt>${a}</dt><dd>${b}</dd></div>`).join('')}</dl>
    <figure><figcaption><span>连续 ${int(s.ticks)} 刻，共 ${f(s.durationMs/1000,1)} 秒</span>
    <span class="key"><b>TPS</b><b>最长间隔</b><b>有间隔超过 100 ms</b></span></figcaption>
    <div class="plot" tabindex="0" role="region" aria-label="${name}时间线">${chart(t,scale,name)}</div></figure>
    <p class="hint">横向滑动可看完整曲线和表格。每个窗口的准确数值在下方明细中。</p>
    <div class="reading"><p><b>自动保存附近</b>第 6,000 刻和第 12,000 刻所在窗口，最长间隔分别为
    ${f(atSave(t,6000)[7])} ms 和 ${f(atSave(t,12000)[7])} ms。提前分批写入 ${int(save.saveWrites)} 次，单刻最多 ${save.savePeak} 次。</p>
    <p><b>资源和存档</b>JVM 平均使用 ${f(s.jvmCores,3)} 个逻辑核，其中主线程 ${f(s.mainCores,3)} 核，区域线程合计 ${f(s.regionCores,3)} 核。
    并发写盘峰值 ${w.writePeak}，停服后复核 ${int(g.chunks)} 个区块和 ${int(g.sections)} 个切片。</p></div>
    <details><summary>查看本轮全部 120 个窗口</summary>
    ${table(name+'逐窗口数据',['窗口','结束刻','样本','TPS','MSPT','工作 P95','最长工作','平均间隔','间隔 P95','最长间隔','工作 &gt;50','间隔 &gt;100','JVM 核数','主线程','区域线程'],entries)}
    <p>时间单位为毫秒。最后三列是窗口内 CPU 时间折算的平均逻辑核数。工作和间隔的超时列均按次数统计。</p></details></section>`;
}
export function renderField(data){
    const {trials,version,cpu,logicalProcessors,workers}=verifyField(data);
    const find=label=>trials[profiles.findIndex(p=>p.label===label)];
    const current=['prep60-world-4-mid-r','prep60-world-6-mid-j','prep60-world-6-mid-r'].map(find);
    const [low,a,b]=current;
    const steady=current.map(stability);
    const names=['4 / 4 · 一轮','6 / 6 · 第一轮','6 / 6 · 复测'];
    const scale={upper:100*Math.ceil(Math.max(...current.map(t=>t.summary.maxInterval))/100),
        lower:Math.min(18,Math.floor(Math.min(...current.map(t=>t.summary.minTps))))};
    const tabs=names.map((n,i)=>`<input type="radio" name="run" id="r${i}" aria-controls="p${i}"${i===1?' checked':''}><label id="l${i}" for="r${i}">${n}</label>`).join('');
    const panels=current.map((t,i)=>panel(t,names[i],i,scale)).join('');
    const series=trials.flatMap((t,i)=>{
        if(t.windows!==120)return [];
        const run=current.indexOf(t);
        return [[run<0?tag(t,i):highlight('构建 J · '+(run===0?'单轮':run===1?'首测':'复测')),t.experiment.view,...speeds(t),
            f(atSave(t,6000)[7]),f(atSave(t,12000)[7]),f(t.flushMs/1000,2)]];
    }).sort((x,y)=>x[1]-y[1]);
    const complete=trials.map((t,i)=>[profiles[i].label,tag(t,i),t.experiment?.terrain==='normal'?'普通':'平坦',
        t.experiment?.view??4,t.players,t.windows,t.route==='prepare'?'准备':'直接',...speeds(t),f(settled(t)),
        f(t.flushMs/1000),int(t.storage?.regions.chunks??'—'),t.core.slice(0,12)]);
    const enabled=['one','two','three'].map(s=>settled(find('cold60-final-'+s)));
    const stopped=['a','b','c'].map(s=>settled(find('cold60-nohold-'+s)));
    const fast=['a','b'].map(s=>find('prep60-world-4-io-'+s).flushMs/1000);
    const serial=find('prep60-world-4-serial-a').flushMs/1000;
    const six=[a,b],ranged=selector=>six.map(selector).sort((x,y)=>x-y).map(x=>f(x)).join(' 至 ');
    const slowest=Math.max(...six.map(t=>t.summary.maxInterval));
    const scans=trials.filter(t=>t.storage);
    const style=fs.readFileSync(new URL('./e5-report.css',import.meta.url),'utf8').replaceAll('\r\n','\n').trim();
    return `<!doctype html>
<html lang="zh-CN">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<meta http-equiv="Content-Security-Policy" content="default-src 'none'; style-src 'unsafe-inline'; base-uri 'none'; form-action 'none'">
<title>Soil ${version} 开发构建 J · E5 服务器上的 60 人实测</title>
<style>
${style}
</style>
</head>
<body>
<main>
<header><div class="brand"><span>SOIL</span> ${version} · 开发构建 J</div><div>服务端性能实测 &nbsp; / &nbsp; Minecraft 1.20.1 &nbsp; · &nbsp; Forge 47.4.32</div></header>
<h1>E5 能带动 60 人吗？</h1>
<p class="lead">建议从 <strong>4 / 4</strong> 开始试服。60 个模拟客户端在普通地形持续移动时，这一轮平均 ${f(tps(low))} TPS，最低窗口 ${f(low.summary.minTps)} TPS。把视距和模拟距离都调到 6，两轮平均 <strong>${ranged(tps)} TPS</strong>，最长一次开刻间隔为 <strong>${f(slowest)} ms</strong>。</p>
<p class="meta">${cpu} &nbsp; · &nbsp; ${logicalProcessors} 个逻辑核 &nbsp; · &nbsp; ${workers} 条区域线程 &nbsp; · &nbsp; 4 GiB 堆上限 &nbsp; · &nbsp; 无插件和其他模组</p>
<h2>同一版本的三轮长测</h2>
<p>每轮 60 个模拟客户端分散在 15 个地点。下方三轮均使用开发构建 J，未包含后续的写盘修复。选择距离，查看 120 个连续窗口。</p>
<fieldset><legend>视距和模拟距离</legend>${tabs}
${panels}</fieldset>
<h2>掉速持续了多久？</h2>
<p>6 / 6 复测中，连续 <strong>${steady[2].longest} 个窗口</strong>低于 19 TPS。即使排除第 6,000 和 12,000 刻所在的两个窗口，仍有 ${steady[2].otherSlow} 个窗口低于 19 TPS。只优化自动保存时的停顿，未必能解决持续掉速。</p>
${table('每轮 120 个窗口的稳定性',['距离与轮次','低于 19 TPS','低于 18 TPS','最长连续低于 19','平均工作超过 50 ms','其余窗口最长间隔 / ms'],
    steady.map((s,i)=>[names[i],s.slow,s.verySlow,s.longest,s.overBudget,f(s.otherMax)]))}
<p class="fine">前四列数值按窗口计数，按公开记录中的两位小数 TPS 判断。末列排除了两次自动保存所在的窗口。一个窗口包含约 105 个连续刻间隔，时间重合无法证明具体原因。</p>
<h2>从并行写盘到分批存档</h2>
<p>以下各轮都用普通地形。每一步沿用此前的改动。标为构建 J 的三轮使用同一份核心文件。视距与模拟距离取相同值。</p>
${table('60 人长测对照',['主要变化','距离',...headers,'6,000 刻附近','12,000 刻附近','强制存盘 / 秒'],series)}
<p class="fine">两列“附近”给出相应窗口内的最长间隔，单位为毫秒。强制存盘从 60 个客户端全部退出后计时，不计入活动段 TPS。单轮测试会受地形、实体行为和磁盘状态影响。</p>
<h2>一次只变更一个开关</h2>
<div class="compare"><div><h3>多人集中传送</h3><p>同一开发构建，平坦世界、60 人直接传送。关闭短时保留时，落地后最长间隔的三轮中位数为 <strong>${f(median(stopped))} ms</strong>，开启后为 <strong>${f(median(enabled))} ms</strong>，缩短约 ${f((1-median(enabled)/median(stopped))*100,1)}%。</p>
<p class="fine">只统计落地后的稳定过程，不含生成目的地区块所用的时间。</p></div>
<div><h3>写入不同区域文件</h3><p>同一开发构建，普通地形、60 人、距离 4。串行强制存盘用了 <strong>${f(serial)} 秒</strong>，两次并行写盘分别用了 <strong>${f(fast[0])} 秒</strong>和 <strong>${f(fast[1])} 秒</strong>。</p>
<p class="fine">保持同步磁盘写入，每个区域文件只交给一条线程处理。</p></div></div>
<aside><b>两轮未计入统计</b><p>早期开发构建在 60 人离服后强制存盘时停顿约 63 秒，触发看门狗。请保留看门狗和存档备份。</p>
<p>0.5.9 首轮 4/4 正常停服，中段扫描 3 次、写入 0 次，后段写入 2 次。旧脚本要求中段必须写入，因而判定失败。修正检查条件后，使用全新世界复测。下方 ${trials.length} 组记录只包含通过核验的轮次。</p></aside>
<h2>测试范围与完整记录</h2>
<p>所有通过的轮次共核验 ${int(total(trials,t=>t.positions))} 个服务端位置。带独立磁盘扫描的 ${scans.length} 轮共检查 ${int(total(scans,t=>t.storage.regions.chunks))} 个区块。相同坐标在不同世界分别计数。</p>
<details><summary>展开 ${trials.length} 轮测试记录和核心摘要</summary>
${table('全部轮次',['样本编号','版本或对照','世界','距离','玩家','窗口','到达',...headers,'落地间隔 / ms','强制存盘 / 秒','扫描区块','核心 SHA-256 前缀'],complete)}
<p>“落地间隔”取到达确认至位置稳定之间的最长开刻间隔。预加载组在此期间已申请撤销临时票据，随后另行确认全部撤销。“—”表示该轮未采集全量区块扫描。测试仍校验目标地点的实体和物品。</p></details>
<details><summary>测量口径和适用范围</summary><ul>
<li>活动段平均 TPS 按刻数除以总时长计算，上限 20。每个窗口记录连续的完整刻间隔。MSPT 是每刻实际工作的平均毫秒数，不含等待下一刻的空闲时间。</li>
<li>每轮使用新世界。普通地形开启结构生成，和平难度，关闭自然刷怪。普通地形长测在 Y=300 的平台进行，每组 4 名玩家，地点相距 320 格。该组测试在玩家到达前准备区块，之后移除临时加载票。</li>
<li>每轮 60 人长测包括 360 头牛、120 条漏斗运输链和 207,360 个铁锭，共发送 288,000 次移动。停服后核对实体、物品和区域文件。</li>
<li>CPU 核数按进程和线程 CPU 时间折算。现场测试使用同机协议客户端，未覆盖公网延迟、不同模组组合、密集红石或持续开荒。</li>
</ul></details>
<footer>Soil ${version} · 构建 J &nbsp; / &nbsp; 运行 <code>node tools/FieldResults.mjs --check</code> 可在源码目录离线核验。</footer>
</main></body>
</html>
`;
}

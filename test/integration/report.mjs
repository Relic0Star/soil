// Run every report control without a browser, external requests, or game files.
import assert from 'node:assert/strict';
import fs from 'node:fs';
import vm from 'node:vm';
import {cases} from './cases.mjs';
const html=fs.readFileSync('docs/BENCHMARK.html','utf8');
assert.doesNotMatch(html,/<script[^>]+src=|<iframe|<img|\/\*DATA\*\/|fetch\s*\(|XMLHttpRequest/i);
const source=html.match(/<script>([\s\S]+?)<\/script>/)[1];
const data=JSON.parse(source.match(/const data=(.+);/)[1]);
class Element {
    children=[];
    style={};
    attributes={};
    handlers={};
    textContent='';
    append(...args){this.children.push(...args)}
    setAttribute(k,v){this.attributes[k]=v}
    replaceChildren(...args){this.children=args}
    addEventListener(k,f){this.handlers[k]=f}
    click(){this.handlers.click()}
}
const ids=[...html.matchAll(/id="(\w+)"/g)].map(m=>m[1]);
assert.equal(new Set(ids).size,ids.length);
const ui=Object.fromEntries(ids.map(id=>[id,new Element()]));
const document={getElementById:id=>ui[id],createElement:()=>new Element()};
vm.runInNewContext(source,{document},{timeout:3000});
assert.equal(ui.options.children.length,8);
// Results.mjs also reads the saved furnaces for every benchmark during collection.
const plan=cases().map(t=>t.script==='benchmark'?{...t,audit:'machines'}:t);
assert.equal(ui.tests.children.length,plan.length);
assert.equal(data.tests.length,plan.length);
assert.equal(ui.caseCount.textContent,plan.length);
assert.equal(ui.audits.textContent,plan.filter(t=>t.audit).length+' 组另查存档文件');
const labels=new Map(Object.entries({
    packing:'区块段写入',arrivals:'批量传送','tick-index':'随机刻索引',autosave:'分批存盘',
    palette:'区块段计数',drybox:'无流体区块段',borders:'区块交界处的碰撞',sweep:'移动碰撞',watch:'视野区块更新',
    support:'脚下支撑方块',modes:'模式切换',fluids:'实体与流体',walkers:'步行寻路',spawning:'刷怪玩家筛选',
    cpu:'逻辑核占用',viewers:'跨区实体可见性',steps:'脚步声与游戏事件',pages:'方块状态缓存',dispatch:'实体调度采样'
}));
for(const [i,t] of plan.entries()){
    const row=data.tests[i];
    assert.equal(row.id,t.id);
    assert.equal(row.mode,t.mode);
    assert.equal(row.audit,Boolean(t.audit));
    assert.ok(row.group);
    const expected=labels.get(t.id.startsWith('dispatch-')?'dispatch':t.script);
    if(expected)assert.equal(row.group,expected);
    assert.deepEqual(ui.tests.children[i].children.slice(0,4).map(cell=>cell.textContent),
        [row.id,row.group,row.mode,row.audit?'已核对':'—']);
}
assert.equal(data.proof.length,39);
const firstRun=id=>JSON.parse(fs.readFileSync('docs/results/v'+data.version+'/'+id+'.json','utf8')).runs[0];
const live=firstRun('live').first,steps=firstRun('steps').cases[0];
const [,dropCount,dropDetails]=data.proof.find(([name])=>name==='掉落物与 Forge');
assert.equal(dropCount,live.regionalDropTicks.toLocaleString('en-US')+' 次区域线程更新');
for(const [n,label] of [[live.modItemTicks,'模组物品回调'],[live.frictionCalls,'摩擦回调'],
    [live.fluidCalls,'流体移动回调'],[live.expires,'过期事件']])
    assert.match(dropDetails,new RegExp('(?:^|[^0-9])'+n+' 次'+label));
const [,stepCount]=data.proof.find(([name])=>name==='脚步声与游戏事件');
assert.equal(stepCount,'16 只牛，'+steps.handoffs+' 次总交接，脚步与环境声 '+steps.stepAndAmbient+' 次');
for(const script of ['packing','arrivals','tick-index','autosave']){
    const label=labels.get(script);
    assert.equal(data.tests.filter(t=>t.group===label).length,script==='packing'?6:3);
    assert.equal(data.proof.filter(([title])=>title===label).length,1);
}
assert.equal(new Set(data.proof.map(p=>p[0])).size,data.proof.length);
assert.ok(data.proof.some(([title])=>title==='实体调度采样'));
assert.deepEqual(ui.proofs.children.map(card=>card.children.map(field=>field.textContent)),data.proof);
assert.equal(ui.alternating.children.length,32);
assert.deepEqual(data.crossover.map(x=>[x.workers,x.batched]),[[2,true],[4,true],[4,false],[2,false]]);
assert.equal(ui.hash.textContent,data.sha);
assert.equal(data.audited,data.tests.filter(t=>t.audit).length);
let checked=0;
const rounded=n=>Number(n.toFixed(8)).toLocaleString('en-US',{minimumFractionDigits:3,maximumFractionDigits:3});
for(const metric of ['mean','median']){
    ui[metric].click();
    assert.equal(ui[metric].attributes['aria-pressed'],'true');
    assert.equal(ui.crossover.children.length,4);
    assert.ok(ui.statistic.textContent.includes(metric==='mean'?'平均值':'中位数'));
    for(const [k,experiment] of data.crossover.entries()){
        const cells=ui.crossover.children[k].children;
        assert.equal(cells[0].textContent,experiment.workers+' 条 / '+(experiment.batched?'分批':'逐次'));
        const active=experiment.samples.filter(s=>s.enabled);
        const total=key=>active.reduce((n,s)=>n+s[key],0);
        assert.equal(cells[5].textContent.replaceAll(',',''),total('ownerCalls')+' / '+total('rounds'));
        for(const enabled of [false,true]){
            const times=experiment.samples.filter(s=>s.enabled===enabled).map(s=>s.ms).sort((a,b)=>a-b);
            assert.equal(times.length,4);
            const v=metric==='mean'?times.reduce((a,b)=>a+b)/4:(times[1]+times[2])/2;
            assert.equal(cells[enabled?2:1].textContent,rounded(v));
        }
    }
    for(const [i,c] of data.scenarios.entries()){
        const option=ui.options.children[i];
        option.click();
        assert.equal(option.attributes['aria-pressed'],'true');
        assert.equal(ui.options.children.filter(x=>x.attributes['aria-pressed']==='true').length,1);
        assert.equal(ui.title.textContent,c.title);
        assert.equal(ui.windows.children.length,c.current.length);
        const calc=arr=>{
            const a=arr.map(x=>x.ms).sort((a,b)=>a-b);
            const mid=a.length>>1;
            if(metric==='mean')return a.reduce((x,y)=>x+y)/a.length;
            return a.length%2?a[mid]:(a[mid]+a[mid-1])/2;
        };
        const base=calc(c.baseline),rf=calc(c.current);
        assert.equal(ui.baseValue.textContent,rounded(base)+' ms');
        assert.equal(ui.rfValue.textContent,rounded(rf)+' ms');
        for(const [element,values] of [[ui.baseRange,c.baseline],[ui.rfRange,c.current]]){
            const ms=values.map(s=>s.ms);
            assert.equal(element.textContent,'窗口范围 '+rounded(Math.min(...ms))+'–'+rounded(Math.max(...ms))+' ms');
        }
        assert.equal(ui.waitNote.hidden,!c.cooks);
        if(c.stock)for(const count of c.stock)assert.ok(ui.waitNote.textContent.includes(count.toLocaleString('en-US')));
        const width=parseFloat(ui.rfBar.style.width),ref=parseFloat(ui.baseBar.style.width);
        assert.ok(width>0&&ref>0&&width<=100&&ref<=100&&Math.abs(width/ref-rf/base)<0.001);
        if(Math.abs(100*(rf-base)/base)>=.05)assert.ok(ui.difference.textContent.includes(rf>base?'增加':'减少'));
        for(let j=0;j<c.current.length;j++){
            const cells=ui.windows.children[j].children.map(e=>e.textContent);
            assert.equal(cells[1],c.baseline[j].ms.toFixed(3));
            assert.equal(cells[2],c.current[j].ms.toFixed(3));
            assert.ok(cells[3]>=105&&cells[4]>=105);
        }
        checked++;
    }
}
console.log('PASS',checked,'chart states,',data.tests.length,'cases and',data.audited,'save audits');

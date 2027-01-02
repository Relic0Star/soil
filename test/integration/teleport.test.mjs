import assert from 'node:assert/strict';
import {EventEmitter} from 'node:events';
import {test} from 'node:test';
import {followTeleports} from './teleport.mjs';

function client(t,options){
    t.mock.timers.enable({apis:['setTimeout']});
    const bot=new EventEmitter(),writes=[],arrivals=[];
    bot.write=(name,packet)=>writes.push([name,packet]);
    followTeleports(bot,p=>arrivals.push(p),options);
    return {bot,writes,arrivals};
}

const first={teleportId:1,x:120,y:65,z:24,flags:0};
const next={teleportId:2,x:-15,y:80,z:3,flags:0};
const confirm=p=>['teleport_confirm',{teleportId:p.teleportId}];

for(const echo of [true,false])test(`respawn discards the pending arrival (echo=${echo})`,t=>{
    const {bot,writes,arrivals}=client(t,{echo});
    bot.emit('position',first);
    assert.deepEqual(writes,[confirm(first)]);
    t.mock.timers.tick(124);
    bot.emit('respawn',{worldName:'minecraft:the_nether'});
    t.mock.timers.tick(125);
    assert.deepEqual(writes,[confirm(first)]);
    assert.deepEqual(arrivals,[]);

    bot.emit('position',next);
    t.mock.timers.tick(124);
    assert.deepEqual(writes,[confirm(first),confirm(next)]);
    assert.deepEqual(arrivals,[]);
    t.mock.timers.tick(1);
    const expected=[confirm(first),confirm(next)];
    if(echo)expected.push(['position',{x:next.x,y:next.y,z:next.z,onGround:true}]);
    assert.deepEqual(writes,expected);
    assert.deepEqual(arrivals,[next]);
});

test('a newer teleport replaces the pending position and disconnect cancels the last one',t=>{
    const {bot,writes,arrivals}=client(t);
    bot.emit('position',first);
    t.mock.timers.tick(100);
    bot.emit('position',next);
    t.mock.timers.tick(25);
    assert.deepEqual(writes,[confirm(first),confirm(next)]);
    assert.deepEqual(arrivals,[]);
    bot.emit('end');
    t.mock.timers.tick(125);
    assert.deepEqual(writes,[confirm(first),confirm(next)]);
    assert.deepEqual(arrivals,[]);
});

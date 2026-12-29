// Confirm each teleport once, then let the server tick refresh its movement
// origin before sending a stationary position. Echoing it from the packet
// handler can turn a single correction into thousands of same-tick replies.
// If a newer teleport or disconnect arrives first, discard the old position.
// A group test can defer the echo until a server tick barrier confirms that
// the entire group has a new movement origin, including under chunk load.
export function followTeleports(bot,arrived,{echo=true}={}) {
    let pending;
    bot.on('position',p=>{
        clearTimeout(pending);
        bot.write('teleport_confirm',{teleportId:p.teleportId});
        pending=setTimeout(()=>{
            if(echo&&!(p.flags&7))bot.write('position',{x:p.x,y:p.y,z:p.z,onGround:true});
            arrived(p);
        },125);
    });
    bot.once('end',()=>clearTimeout(pending));
}

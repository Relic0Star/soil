package dev.soil.runtime;

import dev.soil.api.Soil;
import dev.soil.api.Soil.*;
import dev.soil.contract.Bridge.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.event.server.PluginDisableEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.plugin.Plugin;

/** Exercise clicks and block changes in a disposable host, without a Minecraft server. */
final class InteractionTest {
    private static final Position POS=new Position("minecraft:overworld",-5,71,8,0,0);
    private static final Hit HIT=new Hit(0.125,0.75,1);
    private static final StackData STACK=new StackData("minecraft:diamond",7,"");
    private static final UseResult DEFAULT=new UseResult(Use.DEFAULT,Use.DEFAULT);
    private static final UseResult RESTRICTED=new UseResult(Use.ALLOW,Use.DENY);
    private static final String STONE="minecraft:stone";
    static final class ClickHost extends BridgeTest {
        final UUID other=new UUID(0,87);
        final List<Position> arrivals=new ArrayList<>();
        int writes;
        ClickHost(Path root) { super(root); }
        @Override public void teleport(UUID id,Position target) {
            super.teleport(id,target);
            arrivals.add(target);
        }
        @Override public User user(UUID id) {
            if (!other.equals(id)) return super.user(id);
            return new User(id,"SoilOther",false,user(user).position(),19,0,20,20,"survival","127.0.0.1");
        }
        @Override public List<Level> levels() {
            var spawn=new Position("minecraft:the_nether",0,70,0,0,0);
            return List.of(super.levels().get(0),new Level(spawn.world(),"world_nether",new UUID(0,2),
                    10,10,1,0,256,spawn,"normal"));
        }
        @Override public boolean loaded(Position p) { return p.x()<1024; }
        @Override public String block(Position p) {
            if (!loaded(p)) throw new AssertionError("read from unloaded chunk");
            return super.block(p);
        }
        @Override public boolean loadedMod(String name) { return name.equals("soilcheck"); }
        @Override public void items(UUID id,Map<Integer,StackData> changes) {
            writes++;
            super.items(id,changes);
        }
    }
    private record Seen(PlayerInteractEvent event,Event.Result block,Event.Result item) {}
    private final ClickHost host;
    private final PluginRuntime runtime=new PluginRuntime();
    private final Listener listener=new Listener(){};
    private final List<Seen> seen=new ArrayList<>();
    private Consumer<PlayerInteractEvent> action;
    private InteractionTest(Path dir) { host=new ClickHost(dir); }
    private Interaction click(StackData stack,boolean offHand,Hit hit,UseResult original) {
        return new Interaction(host.user,POS,STONE,false,hit==null?"WEST":"SOUTH",stack,offHand,hit,original);
    }
    private Interaction right(UseResult original) { return click(STACK,false,HIT,original); }
    private PlayerInteractEvent fire(Interaction click,UseResult expected,Consumer<PlayerInteractEvent> change) {
        int before=seen.size();
        action=change;
        UseResult result;
        try { result=runtime.interact(click); } finally { action=null; }
        host.require(result.equals(expected),"expected "+expected+", got "+result);
        host.require(seen.size()==before+1,"one Bukkit dispatch per representable click");
        var received=seen.get(before);
        host.require(received.block().name().equals(click.original().block().name()) &&
                received.item().name().equals(click.original().item().name()),"Forge input decisions preserved independently");
        return received.event();
    }
    private void noEvent(Interaction click,UseResult expected) {
        int before=seen.size();
        host.require(runtime.interact(click).equals(expected),"unexpected click outcome for "+click.block());
        host.require(seen.size()==before,"Bukkit received a native-only or vetoed action");
    }
    private void rejectWorker(Runnable attempt) throws Exception {
        try {
            CompletableFuture.runAsync(attempt).get(3,TimeUnit.SECONDS);
            throw new AssertionError("worker accessed live interaction state");
        } catch (ExecutionException e) {
            host.require(e.getCause() instanceof IllegalStateException,"wrong thread rejection");
        }
    }
    private void blockIdentity(Block clicked) throws Exception {
        var world=clicked.getWorld();
        var other=Bukkit.getWorld("world_nether");
        var fresh=world.getBlockAt(-5,71,8);
        var blocks=new HashMap<Block,String>();
        blocks.put(clicked,"click");
        host.require(clicked!=fresh && clicked.equals(fresh) && fresh.equals(clicked) &&
                clicked.hashCode()==fresh.hashCode(),"fresh handles share block identity");
        for (var same:List.of(fresh,clicked.getLocation().getBlock(),world.getChunkAt(-1,0).getBlock(11,71,8),
                clicked.getRelative(BlockFace.UP).getRelative(BlockFace.DOWN),
                world.getBlockAt(new Location(world,-4.125,71.75,8.25,90,45))))
            host.require("click".equals(blocks.get(same)),"block lookup by world and floored coordinates");
        var foreign=other.getBlockAt(-5,71,8);
        host.require(!clicked.equals(null) && !clicked.equals(clicked.getLocation()) && !clicked.equals(foreign) &&
                !foreign.equals(clicked) && !blocks.containsKey(foreign),"block identity includes its world");
        for (var face:List.of(BlockFace.EAST,BlockFace.UP,BlockFace.SOUTH))
            host.require(!blocks.containsKey(clicked.getRelative(face)),"distinct block on axis "+face);
        for (var invalid:List.of(foreign.getLocation(),new Location(null,-5,71,8),new Location(world,Double.NaN,71,8),
                new Location(world,-5,Double.POSITIVE_INFINITY,8),new Location(world,-5,71,Double.NEGATIVE_INFINITY))) {
            try { world.getBlockAt(invalid);throw new AssertionError("accepted invalid block location "+invalid); }
            catch (IllegalArgumentException expected) { host.require(true,"invalid block location rejected"); }
        }
        host.require(!world.isChunkLoaded(64,0),"distant chunk is unloaded");
        var distant=world.getBlockAt(1024,71,8);
        var again=world.getBlockAt(distant.getLocation());
        blocks.put(distant,"distant");
        host.require(CompletableFuture.supplyAsync(()->"distant".equals(blocks.get(again))).get(3,TimeUnit.SECONDS),
                "block key comparisons require no owner thread or loaded chunk");
        rejectWorker(distant::getType);
    }
    private void bukkit(Plugin plugin) throws Exception {
        runtime.registerEvent(PlayerInteractEvent.class,listener,EventPriority.NORMAL,(registered,event)->{
            var e=(PlayerInteractEvent)event;
            // Assertions run outside dispatch since the event manager isolates listener failures.
            seen.add(new Seen(e,e.useInteractedBlock(),e.useItemInHand()));
            if (action!=null) action.accept(e);
        },plugin);
        host.require(runtime.interestedInInteract(host.user),"Bukkit listener activates delivery");
        host.items(host.user,Map.of(0,STACK,40,STACK));
        int writes=host.writes;
        var event=fire(right(DEFAULT),DEFAULT,e->e.getItem().setAmount(1));
        var block=event.getClickedBlock();
        host.require(event.getAction()==Action.RIGHT_CLICK_BLOCK && event.getHand()==EquipmentSlot.HAND &&
                event.getBlockFace()==BlockFace.SOUTH && event.getPlayer()==Bukkit.getPlayer(host.user),"main-hand right click");
        host.require(block!=null&&block.getType()==Material.STONE&&block.getX()==-5&&block.getY()==71&&block.getZ()==8,
                "clicked block including negative coordinates");
        blockIdentity(block);
        for (var face:BlockFace.values())
            host.require(block.getFace(block.getRelative(face))==face,"relative block face "+face);
        host.require(block.getFace(block.getRelative(BlockFace.UP,2))==null,"non-adjacent block has no face");
        var relative=event.getClickedPosition();
        var point=event.getInteractionPoint();
        host.require(relative!=null&&relative.getX()==0.125&&relative.getY()==0.75&&relative.getZ()==1,
                "relative hit inside block");
        host.require(point!=null&&point.getWorld()==block.getWorld()&&point.getX()==-4.875&&point.getY()==71.75&&point.getZ()==9,
                "absolute Paper interaction point");
        host.require(event.getItem().getType()==Material.DIAMOND&&event.getItem().getAmount()==1&&
                host.item(host.user,0).equals(STACK)&&host.writes==writes,"Bukkit item is a detached snapshot");
        var off=fire(click(STACK,true,HIT,DEFAULT),DEFAULT,null);
        host.require(off.getHand()==EquipmentSlot.OFF_HAND&&off.getItem().getAmount()==7&&off.getItem()!=event.getItem(),
                "fresh offhand snapshot");
        host.items(host.user,Map.of(0,StackData.EMPTY));
        var left=fire(click(StackData.EMPTY,false,null,DEFAULT),DEFAULT,null);
        host.require(left.getAction()==Action.LEFT_CLICK_BLOCK&&left.getHand()==EquipmentSlot.HAND&&
                left.getBlockFace()==BlockFace.WEST&&left.getClickedPosition()==null&&left.getInteractionPoint()==null,
                "left click has a face but no hit vector");
        host.require(!left.hasItem()&&left.getItem()==null&&left.getMaterial()==Material.AIR,"empty hand stays empty");
        host.items(host.user,Map.of(0,STACK));
        for(var blockUse:Use.values())for(var itemUse:Use.values()) {
            var original=new UseResult(blockUse,itemUse);
            fire(right(original),original,null);
        }
        fire(right(DEFAULT),UseResult.DENIED,e->e.setCancelled(true));
        fire(right(DEFAULT),new UseResult(Use.DENY,Use.DEFAULT),e->e.setUseInteractedBlock(Event.Result.DENY));
        fire(right(DEFAULT),new UseResult(Use.DEFAULT,Use.DENY),e->e.setUseItemInHand(Event.Result.DENY));
        fire(right(DEFAULT),new UseResult(Use.ALLOW,Use.DEFAULT),e->e.setUseInteractedBlock(Event.Result.ALLOW));
        fire(right(DEFAULT),new UseResult(Use.DEFAULT,Use.ALLOW),e->e.setUseItemInHand(Event.Result.ALLOW));
        fire(right(new UseResult(Use.ALLOW,Use.ALLOW)),UseResult.DENIED,e->e.setCancelled(true));
        for(var prior:List.of(RESTRICTED,new UseResult(Use.DENY,Use.ALLOW),UseResult.DENIED)) {
            fire(right(prior),prior,e->{
                e.setCancelled(false);
                e.setUseInteractedBlock(Event.Result.ALLOW);
                e.setUseItemInHand(Event.Result.ALLOW);
            });
        }
        fire(right(RESTRICTED),RESTRICTED,e->e.setUseInteractedBlock(Event.Result.DEFAULT));
        var nested=new ArrayList<UseResult>();
        fire(right(DEFAULT),DEFAULT,e->nested.add(runtime.interact(right(DEFAULT))));
        host.require(nested.equals(List.of(UseResult.DENIED)),"recursive same-player click rejected");
    }
    private final class BlockEvents {
        final Placement placement=new Placement(host.user,List.of(new Replaced(POS,host.state("minecraft:air"))),
                new Position(POS.world(),-5,70,8,0,0),new StackData(STONE,1,""),false);
        final List<Event> events=new ArrayList<>();
        Consumer<Event> next;
        BlockEvents(Plugin plugin) {
            for (var type:List.of(BlockPlaceEvent.class,BlockBreakEvent.class))
                runtime.registerEvent(type,listener,EventPriority.HIGH,(registered,event)->{
                    events.add(event);
                    // Consume the callback once. An unguarded recursive dispatch must fail the count, not overflow.
                    var current=next;
                    next=null;
                    if (current!=null) current.accept(event);
                },plugin);
        }
        private <T extends Event,R> R dispatch(Class<T> type,Consumer<T> change,Supplier<R> send) {
            int before=events.size();
            next=change==null ? null : e->change.accept(type.cast(e));
            R result;
            try { result=send.get(); } finally { next=null; }
            host.require(events.size()==before+1 && type.isInstance(events.get(before)),
                    "exactly one Bukkit dispatch for "+type.getSimpleName());
            return result;
        }
        boolean place(Consumer<BlockPlaceEvent> change) {
            return dispatch(BlockPlaceEvent.class,change,()->runtime.place(placement));
        }
        BreakResult destroy(Consumer<BlockBreakEvent> change) {
            return dispatch(BlockBreakEvent.class,change,()->runtime.breaking(host.user,POS,3));
        }
        void allowed() {
            host.require(!place(null),"subsequent placement allowed");
            var result=destroy(e->e.setExpToDrop(11));
            host.require(!result.cancelled() && result.experience()==11,"subsequent break applies Bukkit experience");
        }
    }
    private void reconnect(Consumer<Runnable> attempt) {
        var previous=Bukkit.getPlayer(host.user);
        var replacements=new ArrayList<Player>();
        attempt.accept(()->{
            runtime.quit(host.user);
            replacements.add(Bukkit.getPlayer(host.user));
        });
        host.require(previous!=null && !previous.isOnline() && replacements.size()==1 && replacements.get(0)!=null &&
                replacements.get(0)!=previous && replacements.get(0)==Bukkit.getPlayer(host.user) && replacements.get(0).isOnline(),
                "callback replaced the login for the same UUID");
    }
    private void movement(Plugin plugin) {
        var from=host.user(host.user).position();
        var redirected=new Position(POS.world(),2,POS.y(),POS.z(),POS.yaw(),POS.pitch());
        class Moves implements Listener {
            final List<String> calls=new ArrayList<>();
            Consumer<PlayerMoveEvent> next;
            Player observed;
            void check(String name,Consumer<PlayerMoveEvent> change,Position expected,String... trace) {
                var player=runtime.api.current(host.user);
                observed=null;
                calls.clear();
                next=change;
                Position result;
                try { result=runtime.moving(host.user,from,POS); }
                finally { next=null; }
                host.require(player!=null && observed==player,name+" movement uses the current login");
                host.require(calls.equals(List.of(trace)),name+" unexpected movement listeners "+calls);
                host.require(Objects.equals(result,expected),name+" unexpected movement result "+result);
            }
            void allowed() { check("fresh",e->{},null,"early","active","monitor"); }
            void retire(String name,Runnable transition) {
                check(name,e->{ e.getTo().setX(2); transition.run(); },from,"early");
                allowed();
            }
            void readTarget(String name,Consumer<PlayerMoveEvent> onRead,Position expected) {
                check(name,e->{
                    e.getFrom().setX(3); // A correction must still use the immutable packet origin.
                    e.setTo(new Location(e.getTo().getWorld(),2,POS.y(),POS.z()) {
                        @Override public double getX() {
                            // Trigger only when the bridge reads the destination after the listeners.
                            if (calls.contains("monitor")) {
                                boolean first=!calls.contains("read");
                                calls.add(first ? "read" : "read-again");
                                if (first) onRead.accept(e);
                            }
                            return super.getX();
                        }
                    });
                },expected,"early","active","monitor","read");
                allowed();
            }
        }
        var probe=new Moves();
        try {
            runtime.registerEvent(PlayerMoveEvent.class,probe,EventPriority.LOWEST,(l,event)->{
                var move=(PlayerMoveEvent)event;
                probe.observed=move.getPlayer();
                probe.next.accept(move);
                // A thrown callback must not count as a completed edit or transition.
                probe.calls.add("early");
            },plugin);
            runtime.registerEvent(PlayerMoveEvent.class,probe,EventPriority.HIGH,(l,e)->probe.calls.add("active"),plugin,true);
            runtime.registerEvent(PlayerMoveEvent.class,probe,EventPriority.MONITOR,(l,e)->
                    probe.calls.add(((PlayerMoveEvent)e).isCancelled() ? "cancelled" : "monitor"),plugin);
            probe.check("cancel",e->{ e.getTo().setX(2); e.setCancelled(true); },from,"early","cancelled");
            probe.check("redirect",e->e.getTo().setX(2),redirected,"early","active","monitor");
            probe.retire("world change",()->runtime.changedWorld(host.user,"minecraft:the_nether"));
            probe.retire("respawn",()->runtime.respawn(host.user));
            reconnect(rejoin->probe.retire("reconnect",rejoin));
            probe.check("NaN",e->e.getTo().setX(Double.NaN),from,"early","active","monitor");
            probe.check("outside map",e->e.getTo().setZ(-30_000_000),from,"early","active","monitor");
            probe.check("infinite yaw",e->e.getTo().setYaw(Float.POSITIVE_INFINITY),from,"early","active","monitor");
            probe.check("missing world",e->e.getTo().setWorld(null),from,"early","active","monitor");
            probe.allowed();
            probe.readTarget("throwing getter",e->{ throw new AssertionError("expected movement getter failure"); },from);
            probe.readTarget("cancel during read",e->e.setCancelled(true),from);
            probe.readTarget("replace during read",e->e.setTo(e.getFrom().clone()),from);
            probe.readTarget("valid getter",e->{},redirected);
        } finally { HandlerList.unregisterAll(probe); }
    }
    private void teleport(Plugin plugin,boolean async) {
        var target=new Position(POS.world(),1,71,8,0,0);
        var redirected=new Position(POS.world(),2,71,8,0,0);
        class Probe implements Listener {
            final List<String> calls=new ArrayList<>();
            Consumer<PlayerTeleportEvent> next;
            Player observed;
            void check(String name,Consumer<PlayerTeleportEvent> change,Position expected,String... trace) {
                var label=(async ? "async " : "sync ")+name;
                var player=runtime.api.current(host.user);
                int before=host.arrivals.size();
                calls.clear();
                observed=null;
                next=change;
                boolean moved;
                try {
                    var location=runtime.api.location(target);
                    if (async) {
                        var future=player.teleportAsync(location);
                        host.require(future.isDone(),label+" prepared chunk must complete without waiting");
                        moved=future.getNow(false);
                    } else moved=player.teleport(location);
                } finally { next=null; }
                host.require(observed==player && calls.equals(List.of(trace)),label+" unexpected teleport listeners "+calls);
                host.require(moved==(expected!=null),label+" unexpected teleport result "+moved);
                host.require(host.arrivals.subList(before,host.arrivals.size()).equals(expected==null ? List.of() : List.of(expected)),
                        label+" unexpected host teleport");
            }
            void read(String name,Consumer<PlayerTeleportEvent> onRead,Position expected) {
                check(name,e->e.setTo(new Location(e.getFrom().getWorld(),2,71,8) {
                    @Override public double getX() {
                        if (calls.contains("monitor")) {
                            boolean first=!calls.contains("read");
                            calls.add(first ? "read" : "read-again");
                            if (first) onRead.accept(e);
                        }
                        return super.getX();
                    }
                }),expected,"early","monitor","read");
            }
        }
        var probe=new Probe();
        try {
            runtime.registerEvent(PlayerTeleportEvent.class,probe,EventPriority.LOWEST,(l,event)->{
                var teleport=(PlayerTeleportEvent)event;
                probe.observed=teleport.getPlayer();
                probe.next.accept(teleport);
                probe.calls.add("early");
            },plugin);
            runtime.registerEvent(PlayerTeleportEvent.class,probe,EventPriority.MONITOR,(l,e)->
                    probe.calls.add(((PlayerTeleportEvent)e).isCancelled() ? "cancelled" : "monitor"),plugin);
            probe.check("cancel",e->e.setCancelled(true),null,"early","cancelled");
            probe.read("cancel during read",e->e.setCancelled(true),null);
            probe.read("replace during read",e->e.setTo(e.getFrom().clone()),null);
            reconnect(rejoin->probe.read("reconnect during read",e->rejoin.run(),null));
            probe.read("throwing getter",e->{throw new AssertionError("expected teleport getter failure");},null);
            probe.read("redirect",e->{},redirected);
            probe.check("fresh",e->{},target,"early","monitor");
        } finally { HandlerList.unregisterAll(probe); }
    }
    private void blockListeners(Plugin plugin) {
        var probe=new BlockEvents(plugin);
        host.require(!probe.place(null) && probe.events.get(0) instanceof BlockPlaceEvent placed &&
                placed.getPlayer()==Bukkit.getPlayer(host.user) && placed.getBlockPlaced().getType()==Material.STONE &&
                placed.getBlockReplacedState().getType()==Material.AIR && placed.getBlockAgainst().getY()==70,
                "placement uses the live block and the separate pre-placement snapshot");
        host.require(probe.place(e->e.setBuild(false)) && probe.place(e->e.setCancelled(true)),"both Bukkit placement vetoes");
        host.require(probe.destroy(e->e.setCancelled(true)).cancelled(),"Bukkit break veto");
        expectedFailure(plugin.getName()+" PlayerInteractEvent",error->fire(right(DEFAULT),UseResult.DENIED,e->{
            e.setUseInteractedBlock(Event.Result.ALLOW);
            e.setUseItemInHand(Event.Result.ALLOW);
            throw error;
        }));
        fire(right(DEFAULT),DEFAULT,null);
        expectedFailure(plugin.getName()+" BlockPlaceEvent",error->
                host.require(probe.place(e->{throw error;}),"throwing placement listener vetoes the action"));
        expectedFailure(plugin.getName()+" BlockBreakEvent",error->{
            var result=probe.destroy(e->{e.setExpToDrop(99);throw error;});
            host.require(result.cancelled() && result.experience()!=99,"throwing break listener cannot commit its edits");
        });
        probe.allowed();
        var nested=new ArrayList<Boolean>();
        Runnable recurse=()->{
            nested.add(runtime.place(probe.placement));
            nested.add(runtime.breaking(host.user,POS,3).cancelled());
        };
        host.require(!probe.place(e->recurse.run()) && !probe.destroy(e->recurse.run()).cancelled() &&
                nested.equals(List.of(true,true,true,true)),"place and break callbacks reject both nested actions for the same player");
        probe.allowed();
        reconnect(rejoin->fire(right(DEFAULT),UseResult.DENIED,e->rejoin.run()));
        fire(right(DEFAULT),DEFAULT,null);
        reconnect(rejoin->host.require(probe.place(e->rejoin.run()),"old login cannot authorize placement"));
        reconnect(rejoin->{
            var result=probe.destroy(e->{e.setExpToDrop(99);rejoin.run();});
            host.require(result.cancelled() && result.experience()!=99,"old login cannot authorize a break or edit experience");
        });
        probe.allowed();
        var monitor=new Listener(){};
        var received=new ArrayList<Class<?>>();
        try {
            for (var type:List.of(PlayerInteractEvent.class,BlockPlaceEvent.class,BlockBreakEvent.class))
                runtime.registerEvent(type,monitor,EventPriority.MONITOR,(l,e)->received.add(e.getClass()),plugin);
            reconnect(rejoin->fire(right(DEFAULT),UseResult.DENIED,e->rejoin.run()));
            host.require(probe.place(e->runtime.changedWorld(host.user,"minecraft:the_nether")),
                    "world change retires the placement");
            var result=probe.destroy(e->{e.setExpToDrop(99);runtime.respawn(host.user);});
            host.require(result.cancelled() && result.experience()==3 && received.isEmpty(),
                    "no later listener receives a retired click, place or break");
            fire(right(DEFAULT),DEFAULT,null);
            probe.allowed();
            host.require(received.equals(List.of(PlayerInteractEvent.class,BlockPlaceEvent.class,BlockBreakEvent.class)),
                    "fresh actions after retirement reach the monitor once");
        } finally { HandlerList.unregisterAll(monitor); }
    }
    private void ruleTransitions(Endpoint port) {
        var seenRules=new ArrayList<UUID>();
        try (var first=port.denyBlockClicksWhen(c->{
            runtime.respawn(c.player());
            return false;
        });var later=port.denyBlockClicksWhen(c->seenRules.add(c.player()))) {
            noEvent(right(DEFAULT),UseResult.DENIED);
            host.require(seenRules.isEmpty(),"retired click skipped later rules and Bukkit");
        }
        fire(right(DEFAULT),DEFAULT,null);
        var destroy=breaking();
        var guest=new BlockChange(host.other,destroy.world(),destroy.action(),destroy.blocks());
        var inner=new ArrayList<Boolean>();
        host.require(Bukkit.getPlayer(host.other)!=null,"another active player");
        try (var first=port.denyBlockChangesWhen(c->{
            if (c.player().equals(host.user)) inner.add(runtime.denyChange(guest));
            else {
                runtime.changedWorld(host.user,"minecraft:the_nether");
                inner.add(runtime.denyChange(destroy));
            }
            return false;
        });var later=port.denyBlockChangesWhen(c->{seenRules.add(c.player());return false;})) {
            host.require(runtime.denyChange(destroy) && inner.equals(List.of(true,false)) &&
                    seenRules.equals(List.of(host.other)),"nested change retires only the original player and preserves reentry guard");
        }
        try (var last=port.denyBlockChangesWhen(c->{runtime.respawn(c.player());return false;})) {
            host.require(runtime.denyChange(destroy),"last rule cannot authorize a retired action");
        }
        host.require(!runtime.denyChange(destroy),"fresh change after retirement");
    }
    private void rules(Endpoint port) throws Exception {
        var nativeClicks=List.of(
                new Interaction(host.user,POS,"soiltest:machine",false,"SOUTH",STACK,false,HIT,RESTRICTED),
                new Interaction(host.user,POS,STONE,true,"SOUTH",STACK,false,HIT,RESTRICTED),
                click(new StackData("soiltest:gear",2,"{private:42}"),true,HIT,RESTRICTED),
                click(new StackData("minecraft:diamond",7,"",true),false,HIT,RESTRICTED),
                click(new StackData("minecraft:missing_material",1,""),false,HIT,RESTRICTED));
        var observed=new ArrayList<BlockClick>();
        try(var capture=port.denyBlockClicksWhen(c->{observed.add(c);return false;})) {
            for(var click:nativeClicks) {
                int before=observed.size();
                noEvent(click,click.original());
                var expected=new BlockClick(host.user,POS.world(),-5,71,8,click.block(),"SOUTH",click.stack().key(),
                        click.stack().amount(),click.offHand(),true,true);
                host.require(observed.size()==before+1&&observed.get(before).equals(expected),"exact native click keys and flags");
            }
            fire(click(StackData.EMPTY,false,null,DEFAULT),DEFAULT,null);
            host.require(observed.get(observed.size()-1).equals(new BlockClick(host.user,POS.world(),-5,71,8,STONE,
                    "WEST","minecraft:air",0,false,false,false)),"empty hand and left-click API flags");
            try(var veto=Soil.mod("soilcheck").denyBlockClicksWhen(BlockClick::nativeOnly)) {
                for(var click:nativeClicks)noEvent(click,UseResult.DENIED);
                fire(right(DEFAULT),DEFAULT,null);
            }
            noEvent(nativeClicks.get(0),RESTRICTED);
        }
        ruleFailure(port,error->port.denyBlockClicksWhen(c->{throw error;}),()->noEvent(right(DEFAULT),UseResult.DENIED));
        fire(right(DEFAULT),DEFAULT,null);
        rejectWorker(()->runtime.interact(right(DEFAULT)));
        rejectWorker(()->port.denyBlockClicksWhen(c->true));
        try(var veto=port.denyBlockClicksWhen(c->true)) {
            rejectWorker(veto::close);
            noEvent(right(DEFAULT),UseResult.DENIED);
        }
        fire(right(DEFAULT),DEFAULT,null);
    }
    private void ruleFailure(Endpoint port,Function<RuntimeException,Subscription> register,Runnable check) {
        expectedFailure(port.address(),error->{
            try(var broken=register.apply(error)) { check.run(); }
        });
    }
    private void expectedFailure(String owner,Consumer<RuntimeException> attempt) {
        var injected=new IllegalStateException("expected callback failure");
        var logged=new ArrayList<java.util.logging.LogRecord>();
        var previous=PluginAccess.LOG.getFilter();
        PluginAccess.LOG.setFilter(record->{
            if (record.getThrown()==null || PluginAccess.root(record.getThrown())!=injected)
                return previous==null||previous.isLoggable(record);
            logged.add(record);
            return false;
        });
        try { attempt.accept(injected); }
        finally { PluginAccess.LOG.setFilter(previous); }
        host.require(logged.size()==1&&logged.get(0).getMessage().contains(owner),"failure attributed to "+owner);
    }
    private BlockChange breaking() {
        return new BlockChange(host.user,POS.world(),BlockAction.BREAK,List.of(
                new BlockDelta(-5,71,8,"soiltest:machine",null,true)));
    }
    private void changes(Endpoint port) throws Exception {
        var blocks=List.of(new BlockDelta(-5,71,8,"minecraft:air",STONE,false),
                new BlockDelta(-5,72,8,"minecraft:air","soiltest:machine",true));
        var source=new ArrayList<>(blocks);
        var place=new BlockChange(host.user,POS.world(),BlockAction.PLACE,source);
        source.clear();
        host.require(place.blocks().equals(blocks),"placement snapshots all deltas in order");
        try { place.blocks().clear(); throw new AssertionError("mutable block change"); }
        catch (UnsupportedOperationException expected) {}
        var destroy=breaking();
        var early=new BlockChange(host.user,POS.world(),BlockAction.PLACE,List.of(
                new BlockDelta(-5,71,8,"minecraft:water",null,false)));
        try(var veto=port.denyBlockChangesWhen(c->c.action()==BlockAction.PLACE &&
                c.blocks().stream().anyMatch(b->b.after()==null))) {
            host.require(runtime.denyChange(early) && !runtime.denyChange(place) && !runtime.denyChange(destroy),
                    "placement before the native write has an unknown replacement");
        }
        try {
            new BlockChange(host.user,POS.world(),BlockAction.BREAK,blocks);
            throw new AssertionError("break with guessed replacements");
        } catch (IllegalArgumentException expected) {}
        var observed=new ArrayList<BlockChange>();
        host.require(!runtime.interestedInChanges(host.user),"click listeners do not activate change rules");
        try(var capture=port.denyBlockChangesWhen(c->{observed.add(c);return c.action()==BlockAction.BREAK;})) {
            host.require(runtime.interestedInChanges(host.user) && runtime.interestedInChanges(host.other),
                    "a registered change rule applies to both players");
            host.require(!runtime.denyChange(place)&&runtime.denyChange(destroy),"defer placement and veto break");
            host.require(observed.equals(List.of(place,destroy))&&observed.get(1).blocks().get(0).after()==null,
                    "one callback per change, including a multi-block placement and a break with no replacement");
            try(var veto=Soil.mod("soilcheck").denyBlockChangesWhen(c->c.blocks().stream().anyMatch(BlockDelta::nativeOnly))) {
                rejectWorker(()->runtime.denyChange(place));
                rejectWorker(()->port.denyBlockChangesWhen(c->true));
                rejectWorker(veto::close);
                host.require(runtime.denyChange(place),"one native-only delta vetoes the whole placement");
            }
            host.require(!runtime.denyChange(place),"unsubscribed mod no longer vetoes");
        }
        ruleFailure(port,error->port.denyBlockChangesWhen(c->{throw error;}),
                ()->host.require(runtime.denyChange(place),"change rule failure denies placement"));
        var once=new Subscription[1];
        var nested=new ArrayList<Boolean>();
        once[0]=port.denyBlockChangesWhen(c->{
            once[0].close();
            host.require(!runtime.interestedInChanges(host.other) && !runtime.interestedInBucket(host.other,true) &&
                    !runtime.interestedInBucket(host.other,false),"change guard does not activate another player");
            if (runtime.interestedInChanges(host.user)) nested.add(runtime.denyChange(destroy));
            return false;
        });
        host.require(!runtime.denyChange(place)&&nested.equals(List.of(true)),"same-player reentry denied after last rule closes");
        host.require(!runtime.interestedInChanges(host.user),"change fast path restored after self-removal");
        var registrations=new Subscription[2];
        Predicate<BlockChange> deny=c->true;
        try(var swap=port.denyBlockChangesWhen(c->{
            if (registrations[1]==null) {
                registrations[0].close();
                registrations[1]=port.denyBlockChangesWhen(deny);
            }
            return false;
        })) {
            registrations[0]=port.denyBlockChangesWhen(deny);
            host.require(!runtime.denyChange(place),"removed and replacement rules both skip the current dispatch");
            registrations[0].close();
            host.require(runtime.denyChange(place),"stale handle cannot remove the re-registered rule");
            registrations[1].close();
        }
        host.require(!runtime.interestedInChanges(host.user),"last change rule closed");
    }
    private void checkDisablingOwner(Plugin plugin) {
        var trace=new ArrayList<String>();
        Runnable act=()->{
            if (runtime.denyChange(breaking())) trace.add("stale rule");
            if (runtime.breaking(host.user,POS,3).cancelled()) trace.add("stale veto");
        };
        runtime.registerEvent(BlockBreakEvent.class,listener,EventPriority.NORMAL,
                (l,e)->trace.add("stale listener"),plugin);
        runtime.registerEvent(PluginDisableEvent.class,listener,EventPriority.NORMAL,(l,e)->{
            if (((PluginDisableEvent)e).getPlugin()==plugin) {
                trace.add("disable event");
                act.run();
            }
        },plugin);
        var log=new java.util.logging.Handler() {
            @Override public void publish(java.util.logging.LogRecord record) {
                if (record.getMessage().endsWith("WITNESS disable")) {
                    trace.add("onDisable");
                    act.run();
                }
            }
            @Override public void flush() {}
            @Override public void close() {}
        };
        plugin.getLogger().addHandler(log);
        try (var other=Soil.mod("soilcheck").denyBlockChangesWhen(c->{trace.add("mod rule");return false;})) {
            runtime.disablePlugin(plugin);
        } finally { plugin.getLogger().removeHandler(log); }
        host.require(trace.equals(List.of("disable event","mod rule","onDisable","mod rule")),
                "closing plugin cannot receive a new block transaction "+trace);
    }
    private void lifetime(Plugin plugin,Endpoint port) {
        HandlerList.unregisterAll(listener);
        host.require(!runtime.interestedInInteract(host.user),"click fast path after listener and rule cleanup");
        var once=new Subscription[1];
        var nested=new ArrayList<UseResult>();
        once[0]=port.denyBlockClicksWhen(c->{
            once[0].close();
            host.require(!runtime.interestedInInteract(host.other),"click guard does not activate another player");
            // The Forge adapter also checks interest before calling interact.
            if (runtime.interestedInInteract(host.user)) nested.add(runtime.interact(right(DEFAULT)));
            return false;
        });
        noEvent(right(RESTRICTED),RESTRICTED);
        host.require(nested.equals(List.of(UseResult.DENIED)),"closing the last rule must not bypass same-player reentry protection");
        host.require(!runtime.interestedInInteract(host.user),"click fast path restored after a self-closing rule");
        noEvent(right(DEFAULT),DEFAULT);
        Predicate<BlockClick> deny=c->true;
        var first=port.denyBlockClicksWhen(deny);
        host.require(runtime.interestedInInteract(host.user),"native API works without Bukkit listeners");
        noEvent(right(DEFAULT),UseResult.DENIED);
        first.close();
        var second=port.denyBlockClicksWhen(deny);
        first.close();
        noEvent(right(DEFAULT),UseResult.DENIED);
        Predicate<BlockChange> denyChange=c->true;
        var oldChange=port.denyBlockChangesWhen(denyChange);
        host.require(runtime.denyChange(breaking()),"change veto active before disable");
        runtime.registerEvent(PlayerInteractEvent.class,listener,EventPriority.NORMAL,(l,e)->{},plugin);
        checkDisablingOwner(plugin);
        host.require(!runtime.interestedInInteract(host.user),"disable removes click listeners and rules");
        host.require(!runtime.interestedInChanges(host.user),"disable removes change rules");
        noEvent(right(RESTRICTED),RESTRICTED);
        runtime.enablePlugin(plugin);
        var fresh=Soil.plugin(plugin);
        host.require(fresh!=port,"new enable cycle has a new endpoint");
        boolean rejected=false;
        try { port.denyBlockClicksWhen(deny); }
        catch (IllegalStateException expected) { rejected=true; }
        host.require(rejected,"disabled endpoint cannot register another click rule");
        try { port.denyBlockChangesWhen(denyChange); throw new AssertionError("disabled endpoint registered a change rule"); }
        catch (IllegalStateException expected) {}
        try(var replacement=fresh.denyBlockChangesWhen(denyChange)) {
            oldChange.close();
            host.require(runtime.denyChange(breaking()),"old enable cycle cannot revoke a new change rule");
        }
        host.require(!runtime.interestedInChanges(host.user),"change fast path after re-enable and cleanup");
        try(var replacement=fresh.denyBlockClicksWhen(deny)) {
            second.close();
            noEvent(right(DEFAULT),UseResult.DENIED);
        }
        host.require(!runtime.interestedInInteract(host.user),"last rule closed");
        noEvent(right(DEFAULT),DEFAULT);
    }
    private void run() throws Exception {
        try {
            runtime.start(host);
            runtime.ready();
            var plugin=runtime.getPlugin("SoilWelcome");
            host.require(plugin!=null&&plugin.isEnabled()&&Bukkit.getPlayer(host.user)!=null,"live fixture player and plugin");
            var endpoint=Soil.plugin(plugin);
            host.require(!runtime.interestedInInteract(host.user),"no click hooks at startup");
            noEvent(right(RESTRICTED),RESTRICTED);
            bukkit(plugin);
            rules(endpoint);
            changes(endpoint);
            ruleTransitions(endpoint);
            blockListeners(plugin);
            lifetime(plugin,endpoint);
            movement(plugin);
            teleport(plugin,false);
            teleport(plugin,true);
            PickupTest.run(host,runtime);
            HopperTest.run(host,runtime);
            BucketTest.run(host,runtime);
            EntityUseTest.run(host,runtime);
            HandActionsTest.run(host,runtime);
            CommandTreeTest.run(host,runtime);
            CommandBindingTest.run(host,runtime);
        } finally {
            HandlerList.unregisterAll(listener);
            runtime.close();
        }
        System.out.println("PASS "+host.checks+" block interaction, pickup, native veto and lifecycle checks (including hotbar actions)");
    }
    public static void main(String[] args) throws Exception {
        Path out=Path.of(args[0]),dir=Files.createTempDirectory(out,"interaction-");
        Files.createDirectory(dir.resolve("plugins"));
        Files.copy(out.resolve("test-bukkit.jar"),dir.resolve("plugins/welcome.jar"));
        new InteractionTest(dir).run();
    }
}

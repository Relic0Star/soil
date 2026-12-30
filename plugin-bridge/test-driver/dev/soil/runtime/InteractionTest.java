package dev.soil.runtime;

import dev.soil.api.Soil;
import dev.soil.api.Soil.*;
import dev.soil.contract.Bridge.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;
import java.util.function.Predicate;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.event.*;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.plugin.Plugin;

/** Exercise the click boundary in a disposable host, without a Minecraft server. */
final class InteractionTest {
    private static final Position POS=new Position("minecraft:overworld",-5,71,8,0,0);
    private static final Hit HIT=new Hit(0.125,0.75,1);
    private static final StackData STACK=new StackData("minecraft:diamond",7,"");
    private static final UseResult DEFAULT=new UseResult(Use.DEFAULT,Use.DEFAULT);
    private static final UseResult RESTRICTED=new UseResult(Use.ALLOW,Use.DENY);
    private static final String STONE="minecraft:stone";
    private static final class ClickHost extends BridgeTest {
        int writes;
        ClickHost(Path root) { super(root); }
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
            throw new AssertionError("worker accessed live click state");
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
        host.require(runtime.interestedInInteract(),"Bukkit listener activates delivery");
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
        var injected=new IllegalStateException("expected click rule failure");
        var logged=new ArrayList<java.util.logging.LogRecord>();
        var previous=PluginAccess.LOG.getFilter();
        PluginAccess.LOG.setFilter(record->{
            if (record.getThrown()!=injected) return previous==null||previous.isLoggable(record);
            logged.add(record);
            return false;
        });
        try(var broken=port.denyBlockClicksWhen(c->{throw injected;})) {
            noEvent(right(DEFAULT),UseResult.DENIED);
        } finally { PluginAccess.LOG.setFilter(previous); }
        host.require(logged.size()==1&&logged.get(0).getMessage().contains(port.address()),"rule failure attributed to owner");
        fire(right(DEFAULT),DEFAULT,null);
        rejectWorker(()->runtime.interact(right(DEFAULT)));
        rejectWorker(()->port.denyBlockClicksWhen(c->true));
        try(var veto=port.denyBlockClicksWhen(c->true)) {
            rejectWorker(veto::close);
            noEvent(right(DEFAULT),UseResult.DENIED);
        }
        fire(right(DEFAULT),DEFAULT,null);
    }
    private void lifetime(Plugin plugin,Endpoint port) {
        HandlerList.unregisterAll(listener);
        host.require(!runtime.interestedInInteract(),"click fast path after listener and rule cleanup");
        var once=new Subscription[1];
        var nested=new ArrayList<UseResult>();
        once[0]=port.denyBlockClicksWhen(c->{
            once[0].close();
            // The Forge adapter also checks interest before calling interact.
            if (runtime.interestedInInteract()) nested.add(runtime.interact(right(DEFAULT)));
            return false;
        });
        noEvent(right(RESTRICTED),RESTRICTED);
        host.require(nested.equals(List.of(UseResult.DENIED)),"closing the last rule must not bypass same-player reentry protection");
        host.require(!runtime.interestedInInteract(),"click fast path restored after a self-closing rule");
        noEvent(right(DEFAULT),DEFAULT);
        Predicate<BlockClick> deny=c->true;
        var first=port.denyBlockClicksWhen(deny);
        host.require(runtime.interestedInInteract(),"native API works without Bukkit listeners");
        noEvent(right(DEFAULT),UseResult.DENIED);
        first.close();
        var second=port.denyBlockClicksWhen(deny);
        first.close();
        noEvent(right(DEFAULT),UseResult.DENIED);
        runtime.registerEvent(PlayerInteractEvent.class,listener,EventPriority.NORMAL,(l,e)->{},plugin);
        runtime.disablePlugin(plugin);
        host.require(!runtime.interestedInInteract(),"disable removes click listeners and rules");
        noEvent(right(RESTRICTED),RESTRICTED);
        runtime.enablePlugin(plugin);
        var fresh=Soil.plugin(plugin);
        host.require(fresh!=port,"new enable cycle has a new endpoint");
        boolean rejected=false;
        try { port.denyBlockClicksWhen(deny); }
        catch (IllegalStateException expected) { rejected=true; }
        host.require(rejected,"disabled endpoint cannot register another click rule");
        try(var replacement=fresh.denyBlockClicksWhen(deny)) {
            second.close();
            noEvent(right(DEFAULT),UseResult.DENIED);
        }
        host.require(!runtime.interestedInInteract(),"last rule closed");
        noEvent(right(DEFAULT),DEFAULT);
    }
    private void run() throws Exception {
        try {
            runtime.start(host);
            runtime.ready();
            var plugin=runtime.getPlugin("SoilWelcome");
            host.require(plugin!=null&&plugin.isEnabled()&&Bukkit.getPlayer(host.user)!=null,"live fixture player and plugin");
            var endpoint=Soil.plugin(plugin);
            host.require(!runtime.interestedInInteract(),"no click hooks at startup");
            noEvent(right(RESTRICTED),RESTRICTED);
            bukkit(plugin);
            rules(endpoint);
            lifetime(plugin,endpoint);
        } finally {
            HandlerList.unregisterAll(listener);
            runtime.close();
        }
        System.out.println("PASS "+host.checks+" block interaction, native veto and lifecycle checks");
    }
    public static void main(String[] args) throws Exception {
        Path out=Path.of(args[0]),dir=Files.createTempDirectory(out,"interaction-");
        Files.createDirectory(dir.resolve("plugins"));
        Files.copy(out.resolve("test-bukkit.jar"),dir.resolve("plugins/welcome.jar"));
        new InteractionTest(dir).run();
    }
}

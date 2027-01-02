package check.welcome;

import dev.soil.api.Soil;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;
import org.bukkit.*;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.*;
import org.bukkit.event.*;
import org.bukkit.event.player.PlayerArmorStandManipulateEvent;
import org.bukkit.event.player.PlayerEvent;
import org.bukkit.event.player.PlayerInteractAtEntityEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.server.PluginDisableEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.util.Vector;

/** Each check follows one client packet. A Forge veto must leave all four event lists silent. */
public final class EntityUseProbe implements Listener {
    private static final List<String> STEPS=List.of(
            "frame forge","frame deny","frame guard","frame allow","rotate deny","rotate guard","rotate allow",
            "glow forge","glow deny","glow guard","glow allow","glowturn guard","glowturn allow",
            "stand forge","stand deny","stand guard","stand allow",
            "take locked","take guard","take allow","rewear allow",
            "creative guard","creative allow","split guard","split allow");
    private enum Target {
        FRAME(101,EntityType.ITEM_FRAME,Material.DIAMOND),
        GLOW(102,EntityType.GLOW_ITEM_FRAME,Material.EMERALD),
        STAND(103,EntityType.ARMOR_STAND,Material.IRON_HELMET),
        PUMPKIN(104,EntityType.ARMOR_STAND,Material.CARVED_PUMPKIN);

        final UUID id;
        final EntityType type;
        final Material item;
        final String tag;
        Target(int marker,EntityType type,Material item) {
            id=UUID.fromString("00000000-0000-4000-8000-000000000"+marker);
            this.type=type;
            this.item=item;
            tag="soil_entity:"+marker+"s";
        }
    }
    private static EntityUseProbe active;
    private final Welcome plugin;
    private final Player player;
    private final World world;
    private final Class<? extends PlayerEvent> changeType;
    private final HandlerList changeHandlers;
    private final Method getFrame,getStack,getAction;
    private final Map<Target,Integer> ids=new EnumMap<>(Target.class);
    private int next;
    private String step;
    private Target target;
    private record Snapshot(Cancellable event,Entity target,Supplier<ItemStack> read) {
        void check(boolean cancelled) {
            require(event.isCancelled()==cancelled,"unexpected final cancellation for "+event.getClass().getSimpleName());
            expired(target::getLocation);
            expired(read::get);
        }
    }
    private Snapshot seen,manipulated,changed;
    private int ordinaryCalls,preciseCalls,manipulations,changes,failures;

    private EntityUseProbe(Welcome plugin,Player player) {
        this.plugin=plugin;
        this.player=player;
        world=player.getWorld();
        // This fixture compiles against Spigot. The Paper event is mandatory for this probe.
        try {
            changeType=Class.forName("io.papermc.paper.event.player.PlayerItemFrameChangeEvent").asSubclass(PlayerEvent.class);
            changeHandlers=(HandlerList)changeType.getMethod("getHandlerList").invoke(null);
            getFrame=changeType.getMethod("getItemFrame");
            getStack=changeType.getMethod("getItemStack");
            getAction=changeType.getMethod("getAction");
        } catch (ReflectiveOperationException failure) {
            throw new AssertionError("Entity use missing Paper frame event",failure);
        }
    }
    private void install() {
        var manager=Bukkit.getPluginManager();
        try {
            manager.registerEvents(this,plugin);
            manager.registerEvent(changeType,this,EventPriority.NORMAL,(listener,event)->change(changeType.cast(event)),plugin);
            registrations(1);
        } catch (RuntimeException | Error failure) {
            stop();
            throw failure;
        }
    }
    private static void require(boolean ok,String message) {
        if (!ok) throw new AssertionError("Entity use "+message);
    }
    private void witness(String step) { plugin.getLogger().info("WITNESS entityprobe "+step); }
    private void registrations(int expected) {
        registrations(expected,PlayerInteractEntityEvent.getHandlerList(),PlayerInteractAtEntityEvent.getHandlerList(),
                PlayerArmorStandManipulateEvent.getHandlerList(),changeHandlers,
                PlayerQuitEvent.getHandlerList(),PluginDisableEvent.getHandlerList());
    }
    private void registrations(int expected,HandlerList... lists) {
        for (var list:lists) {
            int count=0;
            for (var entry:list.getRegisteredListeners()) if (entry.getListener()==this) count++;
            require(count==expected,"wrong listener count "+count+" expected "+expected);
        }
    }
    private void specializedOnly(HandlerList present,HandlerList absent) {
        var handlers=present.getRegisteredListeners();
        require(PlayerInteractEntityEvent.getHandlerList().getRegisteredListeners().length==0 &&
                PlayerInteractAtEntityEvent.getHandlerList().getRegisteredListeners().length==0 &&
                absent.getRegisteredListeners().length==0 &&
                handlers.length==1 && handlers[0].getListener()==this,"expected only the specialized listener "+step);
        registrations(1,PlayerQuitEvent.getHandlerList(),PluginDisableEvent.getHandlerList());
    }
    private void stop() {
        HandlerList.unregisterAll(this);
        if (active==this) active=null;
        registrations(0);
        require(HandlerList.getRegisteredListeners(plugin).stream().noneMatch(e->e.getListener()==this),
                "listener survived cleanup");
    }
    @EventHandler public void quit(PlayerQuitEvent event) { if (event.getPlayer()==player) stop(); }
    @EventHandler public void disable(PluginDisableEvent event) { if (event.getPlugin()==plugin) stop(); }

    public static void command(Welcome plugin,Player player,String[] args) {
        require(Boolean.getBoolean("soilcheck.clicks") && Bukkit.isPrimaryThread() &&
                player.getName().equals("SoilTester") && Bukkit.getPlayer(player.getUniqueId())==player &&
                args.length>=2 && args[0].equals("entityprobe"),"command or session");
        var probe=active;
        require(probe==null || probe.plugin==plugin && probe.player==player,"stale session");
        if (args.length==2 && args[1].equals("cleanup")) {
            if (probe!=null) probe.stop();
            plugin.getLogger().info("WITNESS entityprobe cleanup");
            return;
        }
        if (args.length==2 && args[1].equals("setup")) {
            require(probe==null && player.getGameMode()==GameMode.SURVIVAL && player.getInventory().isEmpty(),
                    "duplicate setup or initial inventory");
            probe=new EntityUseProbe(plugin,player);
            probe.install();
            active=probe;
            probe.witness("ready");
            return;
        }
        require(probe!=null && probe.failures==0,"missing setup or failed callback");
        if (args.length==2 && args[1].equals("check")) {
            probe.check();
            return;
        }
        require(probe.step==null,"unchecked action");
        if (args.length==2 && args[1].equals("verify")) {
            require(probe.next==STEPS.size() && probe.ids.values().stream().distinct().count()==Target.values().length &&
                    player.getInventory().isEmpty(),
                    "incomplete sequence or leftover player item");
            require(probe.ordinaryCalls==9 && probe.preciseCalls==7 && probe.manipulations==9 &&
                    probe.changes==8 && probe.failures==0,"callback totals "+probe.ordinaryCalls+"/"+
                    probe.preciseCalls+"/"+probe.manipulations+"/"+probe.changes+"/"+probe.failures);
            probe.stop();
            probe.witness("verified");
            return;
        }
        require(args.length==3 && probe.next<STEPS.size() &&
                STEPS.get(probe.next).equals(args[1]+" "+args[2]),"unexpected step");
        probe.step=STEPS.get(probe.next);
        probe.target=switch (args[1]) {
            case "frame","rotate" -> Target.FRAME;
            case "glow","glowturn" -> Target.GLOW;
            case "creative","split" -> Target.PUMPKIN;
            default -> Target.STAND;
        };
        if (probe.step.equals("glowturn guard") || probe.step.equals("creative guard")) {
            // Leave only the specialized action listener plus quit and disable.
            PlayerInteractEntityEvent.getHandlerList().unregister(probe);
            PlayerInteractAtEntityEvent.getHandlerList().unregister(probe);
            if (probe.glowTurn()) PlayerArmorStandManipulateEvent.getHandlerList().unregister(probe);
            else probe.changeHandlers.unregister(probe);
        }
        probe.hands(false);
        probe.witness("armed "+probe.step);
    }

    private static void expired(Runnable read) {
        try { read.run();throw new AssertionError("Interaction snapshot survived its callback"); }
        catch (IllegalStateException expected) { /* callback-scoped */ }
    }
    private void check() {
        require(step!=null && (seen==null)==(step.endsWith(" forge") || glowTurn() || target==Target.PUMPKIN),
                "missing or extra callback "+step);
        require((manipulated!=null)==expectsManipulation(),"missing or extra manipulation "+step);
        require((changed!=null)==expectsChange(),"missing or extra frame change "+step);
        if (seen!=null) seen.check(step.endsWith(" deny"));
        if (manipulated!=null) manipulated.check(step.endsWith(" guard"));
        if (changed!=null) changed.check(step.endsWith(" guard"));
        hands(true);
        if (step.equals("glowturn allow")) {
            // Reinstall the full set once, including the two lifecycle handlers.
            HandlerList.unregisterAll(this);
            install();
        }
        witness("checked "+step);
        step=null;
        seen=null;
        manipulated=null;
        changed=null;
        next++;
    }
    private boolean glowTurn() { return step.startsWith("glowturn "); }
    private boolean rotating() { return step.startsWith("rotate ") || glowTurn(); }
    private boolean taking() { return step.startsWith("take "); }
    private boolean expectsChange() {
        return (target==Target.FRAME || target==Target.GLOW) && (step.endsWith(" guard") || step.endsWith(" allow"));
    }
    private boolean expectsManipulation() {
        if (target==Target.PUMPKIN) return true;
        return switch (step) {
            case "stand guard","stand allow","take guard","take allow","rewear allow" -> true;
            default -> false;
        };
    }
    private void item(ItemStack stack,boolean present) {
        item(stack,present ? 1 : 0);
    }
    private void item(ItemStack stack,int count) {
        require(stack!=null && (count>0 ? stack.getType()==target.item && stack.getAmount()==count &&
                matchesTag(stack.getItemMeta().getAsString()) : stack.getType()==Material.AIR),
                "wrong item or tag "+step);
    }
    private boolean matchesTag(String tag) {
        if (target!=Target.STAND) return tag.equals("{"+target.tag+"}");
        return tag.equals("{Damage:0,"+target.tag+"}") || tag.equals("{"+target.tag+",Damage:0}");
    }
    private void hands(boolean after) {
        var inventory=player.getInventory();
        var mode=step.startsWith("creative ") ? GameMode.CREATIVE : GameMode.SURVIVAL;
        require(player.getWorld()==world && player.getGameMode()==mode &&
                inventory.getHeldItemSlot()==0,"world, mode or selection "+step);
        if (target==Target.PUMPKIN) {
            specializedOnly(PlayerArmorStandManipulateEvent.getHandlerList(),changeHandlers);
            item(inventory.getItemInMainHand(),after && step.equals("split allow") ? 1 : 2);
            item(inventory.getItemInOffHand(),false);
            return;
        }
        if (glowTurn()) specializedOnly(changeHandlers,PlayerArmorStandManipulateEvent.getHandlerList());
        if (target==Target.FRAME) {
            item(inventory.getItemInMainHand(),rotating() || after && step.equals("frame allow") ? 2 : 3);
            item(inventory.getItemInOffHand(),false);
            return;
        }
        boolean loaded=taking() ? after && step.equals("take allow") :
                !rotating() && !(after && step.endsWith(" allow"));
        item(inventory.getItemInMainHand(),loaded && target!=Target.GLOW);
        item(inventory.getItemInOffHand(),loaded && target==Target.GLOW);
    }

    @EventHandler public void ordinary(PlayerInteractEntityEvent event) { use(event,false); }
    @EventHandler public void precise(PlayerInteractAtEntityEvent event) { use(event,true); }
    private void session(PlayerEvent event) {
        require(event.getPlayer()==player && active==this && failures==0 && step!=null &&
                Bukkit.isPrimaryThread() && !event.isAsynchronous() && event instanceof Cancellable c && !c.isCancelled() &&
                Bukkit.getPlayer(player.getUniqueId())==player,"unexpected callback "+step);
        hands(false);
    }
    private int identity(Entity entity) {
        var at=entity.getLocation();
        int id=entity.getEntityId();
        boolean stand=target.type==EntityType.ARMOR_STAND;
        require(target.id.equals(entity.getUniqueId()) && entity.getType()==target.type && id>0 &&
                ids.computeIfAbsent(target,k->id)==id && at.getWorld()==world && at.getX()==8.5 &&
                at.getY()==(stand ? 82 : 83.5) && at.getZ()==(stand ? 11.5 : 11.96875),
                "wrong target or position "+step);
        at.setX(0);
        require(entity.getLocation().getX()==8.5,"shared location");
        return id;
    }
    private void use(PlayerInteractEntityEvent event,boolean precise) {
        try {
            session(event);
            require(!step.endsWith(" forge") && !glowTurn() && seen==null && manipulated==null && changed==null,
                    "unexpected interaction "+step);
            require(precise==(target==Target.STAND) &&
                    event.getClass()==(precise ? PlayerInteractAtEntityEvent.class : PlayerInteractEntityEvent.class) &&
                    event.getHandlers()==(precise ? PlayerInteractAtEntityEvent.getHandlerList() :
                            PlayerInteractEntityEvent.getHandlerList()) &&
                    event.getHand()==(target==Target.GLOW ? EquipmentSlot.OFF_HAND : EquipmentSlot.HAND),
                    "wrong event list or hand "+step);
            int entityId=identity(event.getRightClicked());
            if (precise) {
                var hit=(PlayerInteractAtEntityEvent)event;
                hit.getClickedPosition().setX(99);
                require(hit.getClickedPosition().equals(new Vector(0,1.75,0)),"shared or incorrect local hit");
                seen=standView(event);
                preciseCalls++;
            } else {
                seen=frameView(event,(ItemFrame)event.getRightClicked());
                ordinaryCalls++;
            }
            if (step.endsWith(" deny")) event.setCancelled(true);
            witness("seen "+step+" entityId="+entityId);
        } catch (RuntimeException | Error failure) {
            failures++;
            event.setCancelled(true);
            throw failure;
        }
    }
    private Object read(Method getter,PlayerEvent event) {
        try { return getter.invoke(event); }
        catch (ReflectiveOperationException failure) {
            throw new AssertionError("Entity use "+getter.getName()+" "+step,failure);
        }
    }
    private void nestedRotation() {
        try {
            var reply=Soil.plugin(plugin).call("mod:soilcheck/framenested",
                    player.getUniqueId().toString().getBytes(StandardCharsets.UTF_8));
            require(Arrays.equals(reply,"blocked".getBytes(StandardCharsets.UTF_8)),"other hand rotated the active frame");
        } catch (Exception failure) { throw new IllegalStateException("Nested frame check failed",failure); }
    }
    private void change(PlayerEvent event) {
        var cancellable=(Cancellable)event;
        try {
            session(event);
            require(expectsChange() && changed==null && event.getClass()==changeType &&
                    event.getHandlers()==changeHandlers,"unexpected frame change "+step);
            if (glowTurn()) require(seen==null,"generic callback before frame-only rotation "+step);
            else {
                require(seen!=null && seen.event().getClass()==PlayerInteractEntityEvent.class,
                        "missing ordinary callback before frame change "+step);
                seen.check(false);
            }
            var frame=(ItemFrame)read(getFrame,event);
            int entityId=identity(frame);
            require(((Enum<?>)read(getAction,event)).name().equals(rotating() ? "ROTATE" : "PLACE"),"frame action "+step);
            // PLACE reports the held stack, ROTATE the displayed stack. The frame is still unchanged.
            item((ItemStack)read(getStack,event),target==Target.FRAME && !rotating() ? 3 : 1);
            changed=frameView(cancellable,frame);
            if (step.equals("glowturn guard")) nestedRotation();
            if (step.endsWith(" guard")) cancellable.setCancelled(true);
            changes++;
            witness("change "+step+" entityId="+entityId);
        } catch (RuntimeException | Error failure) {
            failures++;
            cancellable.setCancelled(true);
            throw failure;
        }
    }
    @EventHandler public void manipulate(PlayerArmorStandManipulateEvent event) {
        try {
            session(event);
            require(expectsManipulation() && manipulated==null &&
                    event.getClass()==PlayerArmorStandManipulateEvent.class &&
                    event.getHandlers()==PlayerArmorStandManipulateEvent.getHandlerList() &&
                    event.getHand()==EquipmentSlot.HAND && event.getSlot()==EquipmentSlot.HEAD,
                    "unexpected manipulation order, list, hand or slot "+step);
            if (target==Target.PUMPKIN) require(seen==null,"generic callback before manipulation "+step);
            else {
                require(seen!=null && seen.event() instanceof PlayerInteractAtEntityEvent,
                        "missing precise callback before manipulation "+step);
                // The generic event is over, even though the native transaction is still pending.
                seen.check(false);
            }
            int entityId=identity(event.getRightClicked());
            if (target==Target.PUMPKIN) item(event.getPlayerItem(),2);
            else item(event.getPlayerItem(),!taking());
            item(event.getArmorStandItem(),taking());
            manipulated=standView(event);
            if (step.endsWith(" guard")) event.setCancelled(true);
            manipulations++;
            witness("manipulate "+step+" entityId="+entityId);
        } catch (RuntimeException | Error failure) {
            failures++;
            event.setCancelled(true);
            throw failure;
        }
    }
    private Snapshot frameView(Cancellable event,ItemFrame frame) {
        require((frame instanceof GlowItemFrame)==(target==Target.GLOW) &&
                frame.getFacing()==BlockFace.NORTH && frame.getRotation()==Rotation.NONE,"frame pose "+step);
        return inspect(event,frame,frame::getItem,()->frame.setItem(null),rotating());
    }
    private Snapshot standView(PlayerInteractEntityEvent event) {
        var equipment=((ArmorStand)event.getRightClicked()).getEquipment();
        return inspect(event,event.getRightClicked(),equipment::getHelmet,()->equipment.setHelmet(null),taking());
    }
    private Snapshot inspect(Cancellable event,Entity entity,Supplier<ItemStack> read,Runnable write,boolean present) {
        var copy=read.get();
        item(copy,present);
        int count=copy.getAmount();
        copy.setAmount(7);
        try { write.run();throw new AssertionError("Writable interaction snapshot"); }
        catch (UnsupportedOperationException expected) { /* native entity owns the item */ }
        var fresh=read.get();
        require(fresh!=copy && fresh.getAmount()==count,"shared target stack "+step);
        item(fresh,present);
        return new Snapshot(event,entity,read);
    }
}

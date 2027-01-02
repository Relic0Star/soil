package check.welcome;

import java.util.List;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.event.server.PluginDisableEvent;

/** The client sends one position packet, then checks the committed pose on the same connection. */
public final class MoveProbe implements Listener {
    private static final List<String> STEPS=List.of("cancel","redirect","turn","same");
    private static MoveProbe active;
    private final Welcome plugin;
    private final Player player;
    private final World world;
    private int next,calls,monitors;
    private String armed;
    private PlayerMoveEvent observed;
    private boolean failed,monitorValid;

    private MoveProbe(Welcome plugin,Player player) {
        this.plugin=plugin;
        this.player=player;
        world=player.getWorld();
    }
    private static void require(boolean ok,String detail) {
        if (!ok) throw new AssertionError("Move probe "+detail);
    }
    private void witness(String detail) { plugin.getLogger().info("WITNESS moveprobe "+detail); }
    private void clearRound() {
        armed=null;
        observed=null;
        calls=monitors=0;
        monitorValid=false;
    }
    private void stop() {
        clearRound();
        HandlerList.unregisterAll(this);
        if (active==this) active=null;
        detached(plugin);
    }
    private static void detached(Welcome plugin) {
        require(HandlerList.getRegisteredListeners(plugin).stream().noneMatch(e->e.getListener() instanceof MoveProbe),
                "listener still registered");
    }
    private void pose(Location at,double x,float yaw) {
        require(at!=null && at.getWorld()==world && at.getX()==x && at.getY()==64 && at.getZ()==0.5 &&
                at.getYaw()==yaw && at.getPitch()==0,"unexpected pose "+at+" during "+armed);
    }
    private void checkMonitor() {
        int registered=0;
        for (var entry:PlayerMoveEvent.getHandlerList().getRegisteredListeners())
            if (entry.getListener()==this && entry.getPriority()==EventPriority.MONITOR) registered++;
        require(registered==1,"missing or duplicate monitor during "+armed);
        boolean expected=armed.equals("cancel") || armed.equals("redirect");
        require(expected ? monitors==1 && monitorValid : monitors==0,
                "unexpected monitor result during "+armed+" count="+monitors);
    }
    static void command(Welcome plugin,Player player,String[] args) {
        require(Bukkit.isPrimaryThread() && args.length==2 && Bukkit.getPlayer(player.getUniqueId())==player,
                "invalid command or session");
        var action=args[1];
        var probe=active;
        require(probe==null || probe.plugin==plugin && probe.player==player,"replaced login");
        if (action.equals("cleanup")) {
            if (probe!=null) probe.stop();
            else detached(plugin);
            plugin.getLogger().info("WITNESS moveprobe cleanup");
            return;
        }
        if (action.equals("setup")) {
            require(probe==null,"duplicate setup");
            detached(plugin);
            probe=new MoveProbe(plugin,player);
            active=probe;
            try {
                Bukkit.getPluginManager().registerEvents(probe,plugin);
                probe.witness("ready");
            } catch (RuntimeException | Error failure) {
                probe.stop();
                throw failure;
            }
            return;
        }
        require(probe!=null && !probe.failed,"inactive or failed");
        if (action.equals("check")) {
            require(probe.armed!=null && probe.calls==1,"expected exactly one move");
            probe.checkMonitor();
            probe.pose(player.getLocation(),probe.armed.equals("redirect") ? 7.375 : 7.5,
                    probe.armed.equals("turn") ? 90 : 0);
            probe.witness("checked "+probe.armed);
            probe.clearRound();
            probe.next++;
            return;
        }
        require(probe.armed==null,"unchecked move");
        if (action.equals("verify")) {
            require(probe.next==STEPS.size(),"incomplete sequence");
            probe.stop();
            probe.witness("verified");
            return;
        }
        require(probe.next<STEPS.size() && STEPS.get(probe.next).equals(action),"unexpected step "+action);
        probe.pose(player.getLocation(),7.5,0);
        probe.armed=action;
        probe.witness("armed "+action);
    }

    @EventHandler public void move(PlayerMoveEvent event) {
        if (event.getPlayer()!=player || event instanceof PlayerTeleportEvent) return;
        try {
            calls++;
            require(Bukkit.isPrimaryThread() && !event.isAsynchronous() && !event.isCancelled() &&
                    active==this && !failed && armed!=null && calls==1 &&
                    Bukkit.getPlayer(player.getUniqueId())==player,"unexpected callback");
            pose(event.getFrom(),7.5,0);
            pose(event.getTo(),7.625,0);
            pose(player.getLocation(),7.5,0);
            observed=event;
            switch (armed) {
                case "cancel" -> event.setCancelled(true);
                case "redirect" -> event.setTo(new Location(world,7.375,64,0.5));
                case "turn","same" -> {
                    boolean turn=armed.equals("turn");
                    float yaw=turn ? 90 : 0;
                    require(player.teleport(new Location(world,7.5,64,0.5,yaw,0),
                            PlayerTeleportEvent.TeleportCause.COMMAND),"callback teleport failed");
                    pose(player.getLocation(),7.5,yaw);
                    if (turn) event.setCancelled(true);
                    else event.setTo(new Location(world,7.75,64,0.5));
                }
                default -> throw new AssertionError("Unexpected move step");
            }
            witness("seen "+armed);
        } catch (RuntimeException | Error failure) {
            failed=true;
            event.setCancelled(true);
            throw failure;
        }
    }
    // Defer assertions until check so a failing monitor cannot change the native correction.
    @EventHandler(priority=EventPriority.MONITOR,ignoreCancelled=false)
    public void monitor(PlayerMoveEvent event) {
        if (event.getPlayer()!=player || event instanceof PlayerTeleportEvent) return;
        monitors++;
        var to=event.getTo();
        boolean cancel="cancel".equals(armed);
        monitorValid=event==observed && event.isCancelled()==cancel &&
                to!=null && to.getX()==(cancel ? 7.625 : 7.375);
    }
    @EventHandler public void quit(PlayerQuitEvent event) { if (event.getPlayer()==player) stop(); }
    @EventHandler public void disable(PluginDisableEvent event) { if (event.getPlugin()==plugin) stop(); }
}

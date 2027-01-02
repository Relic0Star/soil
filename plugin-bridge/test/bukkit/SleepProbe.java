package check.welcome;

import java.util.Objects;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerTeleportEvent.TeleportCause;
import org.bukkit.scheduler.BukkitTask;

/** Compare two awake ignored players, one real sleeper, and one real sleeper
 * plus an ignored observer in the same night with the normal 100% threshold. */
final class SleepProbe implements Listener {
    private final Welcome plugin;
    private Player observer,sleeper;
    private Location home;
    private World world;
    private long previous,start,night,asleep;
    private BukkitTask pending;
    private boolean ready,clicked,dawn;

    SleepProbe(Welcome plugin) { this.plugin=plugin; }
    private void witness(String step) { plugin.getLogger().info("WITNESS sleep "+step); }
    private static void require(boolean ok,String reason) {
        if (!ok) throw new AssertionError("Sleep proof "+reason);
    }
    private void check(boolean ignoreObserver,boolean ignoreSleeper,boolean inBed) {
        require(Bukkit.isPrimaryThread() && Bukkit.getPlayerExact("SoilTester")==observer &&
                Bukkit.getPlayerExact("SoilAudience")==sleeper && world.getPlayers().size()==2 &&
                observer.getWorld()==world && sleeper.getWorld()==world &&
                observer.getGameMode()==GameMode.CREATIVE && sleeper.getGameMode()==GameMode.CREATIVE,
                "unexpected world or session");
        require(observer.isSleepingIgnored()==ignoreObserver && sleeper.isSleepingIgnored()==ignoreSleeper &&
                !observer.isSleeping() && sleeper.isSleeping()==inBed && sleeper.getBedSpawnLocation()==null,
                "unexpected sleep, ignore or respawn state");
    }
    private void sameNight() {
        require(world.getFullTime()==night+world.getGameTime()-start && world.getTime()>=18000,
                "time must keep advancing normally without skipping");
    }
    @EventHandler public void command(PlayerCommandPreprocessEvent e) {
        var line=e.getMessage();
        if (!(line.equals("/soilhello sleepstart") || line.equals("/soilhello sleepend")) ||
                !e.getPlayer().getName().equals("SoilTester")) return;
        e.setCancelled(true);
        if (line.endsWith("end")) { restore();return; }
        require(world==null && !ready,"duplicate start");
        observer=e.getPlayer();
        sleeper=Objects.requireNonNull(Bukkit.getPlayerExact("SoilAudience"));
        home=sleeper.getLocation().clone();
        world=observer.getWorld();
        previous=world.getFullTime();
        start=world.getGameTime();
        check(false,false,false);
        night=previous-Math.floorMod(previous,24000L)+18000L;
        world.setFullTime(night);
        observer.setSleepingIgnored(true);
        sleeper.setSleepingIgnored(true);
        check(true,true,false);
        witness("ignored");
        pending=Bukkit.getScheduler().runTaskLater(plugin,()->{
            check(true,true,false);
            sameNight();
            require(world.getGameTime()-start>=100,"short awake interval");
            observer.setSleepingIgnored(false);
            sleeper.setSleepingIgnored(false);
            check(false,false,false);
            ready=true;
            witness("awake "+(world.getGameTime()-start));
        },110);
    }
    @EventHandler public void bed(PlayerInteractEvent e) {
        var block=e.getClickedBlock();
        if (block==null || block.getX()!=25 || block.getY()!=64 || block.getZ()!=8) return;
        require(ready && !clicked && e.getPlayer()==sleeper && !e.isCancelled(),"unexpected bed click");
        clicked=true;
        check(false,false,false);
        sameNight();
        pending=Bukkit.getScheduler().runTaskLater(plugin,()->{
            check(false,false,true);
            sameNight();
            asleep=world.getGameTime();
            witness("bed");
            pending=Bukkit.getScheduler().runTaskLater(plugin,this::ignoreObserver,110);
        },5);
    }
    private void ignoreObserver() {
        check(false,false,true);
        sameNight();
        long elapsed=world.getGameTime()-asleep;
        require(elapsed>=100,"short real sleep interval");
        observer.setSleepingIgnored(true);
        check(true,false,true);
        witness("waiting "+elapsed);
        pending=Bukkit.getScheduler().runTaskLater(plugin,()->{
            check(true,false,false);
            long morning=world.getFullTime()-(night+6000L);
            require(morning>=0 && morning<100,"expected the next morning");
            dawn=true;
            witness("dawn "+morning);
        },10);
    }
    private void restore() {
        if (world==null) return;
        if (pending!=null) pending.cancel();
        try {
            observer.setSleepingIgnored(false);
            sleeper.setSleepingIgnored(false);
            // The sleepend command returns the player. Other test listeners
            // deliberately redirect PLUGIN teleports to x=11 and x=12.
            require(sleeper.teleport(home,TeleportCause.COMMAND) && sleeper.getLocation().distanceSquared(home)<1.0e-6,
                    "return to original position");
            check(false,false,false);
        } finally {
            // Restore the original day and preserve real elapsed server ticks.
            long restored=previous+(world.getGameTime()-start);
            world.setFullTime(restored);
            require(world.getFullTime()==restored,"clock restoration");
            world=null;
            home=null;
            sleeper=observer=null;
        }
        if (dawn) witness("restored");
    }
}

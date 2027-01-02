package check.interop;

import dev.soil.api.Soil;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.Plugin;

/** Follow the first SoilAudience connection through the gap between Bukkit and Forge logout. */
final class SessionExit implements Listener {
    private static final String NAME="SoilAudience";
    private final Interaction plugin;
    private Player previous,lateLookup;
    private boolean quit,inspected;
    private int retirements;
    private String retirementLookup;

    SessionExit(Interaction plugin,Soil.Endpoint endpoint) {
        this.plugin=plugin;
        endpoint.listen("sessionexit",this::inspect);
        Bukkit.getPluginManager().registerEvents(this,plugin);
    }
    void arm(Player caller) {
        if (!Bukkit.isPrimaryThread() || !caller.getName().equals("SoilTester") || previous!=null || inspected)
            throw new AssertionError("Unexpected session exit command");
        previous=Bukkit.getPlayerExact(NAME);
        if (previous==null || previous.isSleepingIgnored() || previous.isSleeping())
            throw new AssertionError("Expected an awake observer with no sleep override");
        previous.setSleepingIgnored(true);
        if (!previous.isSleepingIgnored()) throw new AssertionError("Missing original sleep override");
        // SoilInterop compiles against Spigot. The live bridge supplies Paper's entity scheduler.
        try {
            var scheduler=Player.class.getMethod("getScheduler");
            var execute=scheduler.getReturnType().getMethod("execute",Plugin.class,Runnable.class,Runnable.class,long.class);
            Runnable unexpected=()->{ throw new AssertionError("Observer task ran before logout"); };
            if (!Boolean.TRUE.equals(execute.invoke(scheduler.invoke(previous),plugin,unexpected,(Runnable)this::retired,1200L)))
                throw new AssertionError("Observer task was not scheduled");
        } catch (ReflectiveOperationException failure) { throw new AssertionError(failure); }
        plugin.getLogger().info("WITNESS session exit armed");
    }
    @EventHandler public void left(PlayerQuitEvent event) {
        if (event.getPlayer()==previous) quit=true;
    }
    private void retired() {
        if (!Bukkit.isPrimaryThread() || !quit || inspected || previous.isOnline())
            throw new AssertionError("Expected synchronous task retirement after Bukkit quit");
        retirementLookup=lookup(previous.getUniqueId());
        retirements++;
    }
    private byte[] inspect(String sender,byte[] data) {
        var id=UUID.fromString(new String(data,StandardCharsets.UTF_8));
        if (!Bukkit.isPrimaryThread() || !sender.equals("mod:soilcheck") || !quit || inspected ||
                !previous.getUniqueId().equals(id) || previous.isOnline())
            throw new AssertionError("Late logout did not follow the original Bukkit quit");
        inspected=true;
        String result=lookup(id);
        if (retirements!=1 || !"hidden".equals(retirementLookup))
            result="retirements="+retirements+" inline="+retirementLookup+" late="+result;
        return result.getBytes(StandardCharsets.UTF_8);
    }
    private String lookup(UUID id) {
        var byId=Bukkit.getPlayer(id);
        var byName=Bukkit.getPlayerExact(NAME);
        var online=Bukkit.getOnlinePlayers();
        var listed=online.stream().filter(p->p.getUniqueId().equals(id)).findFirst().orElse(null);
        if (online.stream().noneMatch(p->p.getName().equals("SoilTester")))
            throw new AssertionError("Unrelated online player disappeared");
        if (byId==null && byName==null && listed==null) return "hidden";
        if (lateLookup==null) lateLookup=byId!=null ? byId : byName!=null ? byName : listed;
        return "uuid="+(byId!=null)+" exact="+(byName!=null)+" online="+(listed!=null);
    }
    @EventHandler public void joined(PlayerJoinEvent event) {
        var fresh=event.getPlayer();
        if (previous==null || !fresh.getName().equals(NAME)) return;
        if (fresh==lateLookup) throw new AssertionError("Replacement reused a player created during Forge logout");
        if (!inspected || retirements!=1 || lateLookup!=null || fresh==previous || !fresh.getUniqueId().equals(previous.getUniqueId()) ||
                previous.isOnline() || !fresh.isOnline() || fresh.isSleepingIgnored() ||
                Bukkit.getPlayer(fresh.getUniqueId())!=fresh || Bukkit.getPlayerExact(NAME)!=fresh)
            throw new AssertionError("Replacement inherited the retired session or sleep override");
        try {
            previous.setSleepingIgnored(true);
            throw new AssertionError("Retired player can still change the sleep override");
        } catch (IllegalStateException expected) {}
        if (fresh.isSleepingIgnored()) throw new AssertionError("Retired player changed the new connection");
        previous=null;
        plugin.getLogger().info("WITNESS session exit replaced");
    }
}

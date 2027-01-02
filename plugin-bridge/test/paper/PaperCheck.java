package check.paper;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.*;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.player.*;
import org.bukkit.plugin.java.JavaPlugin;

public final class PaperCheck extends JavaPlugin implements Listener {
    private final HotCloseMenu hotClose=new HotCloseMenu(this);
    @Override public void onDisable() { hotClose.save(); }
    @Override public void onEnable() {
        if (!Bukkit.getPluginManager().isPluginEnabled("SoilWelcome")) throw new AssertionError("dependency");
        Bukkit.getPluginManager().registerEvents(this,this);
        // The intentional mid-test restart must not repeat the startup witness.
        if (Boolean.getBoolean("soilcheck.clicks") && hotClose.enable()) return;
        Bukkit.getGlobalRegionScheduler().runDelayed(this, task -> {
            if (!Bukkit.isPrimaryThread() || !"SoilPaper".equals(getPluginMeta().getName()))
                throw new AssertionError("region scheduler");
            getLogger().info("WITNESS paper global");
        }, 3);
    }
    // This command is intercepted only in the disposable integration fixture.
    private int redirects;
    private volatile java.util.concurrent.CountDownLatch replacement;
    private volatile Player previousObserver;
    @EventHandler public void redirect(PlayerTeleportEvent e) {
        if (e.getCause()!=PlayerTeleportEvent.TeleportCause.PLUGIN || e.getTo()==null) return;
        if (e.getTo().getBlockX()==810) throw new AssertionError("cancelled async teleport reached event");
        if (e.getTo().getBlockX()==721) {
            if (!Bukkit.isPrimaryThread() || ++redirects!=1) throw new AssertionError("duplicate or off-thread event");
            e.setTo(new Location(e.getFrom().getWorld(),-703.5,64,0.5));
        }
    }
    @EventHandler public void terrain(PlayerCommandPreprocessEvent e) {
        boolean saved=e.getMessage().equals("/soilhello terrain saved");
        if (!saved && !e.getMessage().equals("/soilhello terrain")) return;
        e.setCancelled(true);
        var p=e.getPlayer();
        var w=p.getWorld();
        int start=Bukkit.getCurrentTick();
        var absent=w.getChunkAtAsync(53,53,false);
        if (absent.isDone() || w.isChunkLoaded(53,53) || w.isChunkLoaded(40,40))
            throw new AssertionError("disk lookup must be asynchronous and cold");
        var first=w.getChunkAtAsync(40,40,!saved);
        var shared=w.getChunkAtAsync(40,40,!saved).thenApply(chunk->{
            if (chunk==null || !Bukkit.isPrimaryThread() || Thread.currentThread().getContextClassLoader()!=getClassLoader())
                throw new AssertionError("disk completion thread or missing terrain");
            var block=w.getBlockAt(641,67,641);
            if (!saved) block.setType(org.bukkit.Material.EMERALD_BLOCK);
            if (block.getType()!=org.bukkit.Material.EMERALD_BLOCK)
                throw new AssertionError("stored terrain marker");
            getLogger().info(saved?"WITNESS stored terrain restored":"WITNESS stored terrain marked");
            return chunk;
        });
        if (first.isDone() || shared.isDone() || !first.cancel(false))
            throw new AssertionError("cold request waited for terrain on owner");
        var cancelled=p.teleportAsync(new Location(w,810.5,64,0.5));
        if (!cancelled.cancel(false)) throw new AssertionError("late cancellation");
        var destination=new Location(w,721.5,64,0.5);
        var move=p.teleportAsync(destination);
        destination.setX(123);
        if (move.isDone()) throw new AssertionError("synchronous terrain load");
        getLogger().info("WITNESS terrain calls returned");
        shared.thenCombine(absent,(chunk,missing)->{
            if (missing!=null || w.isChunkLoaded(53,53) || !Bukkit.isPrimaryThread())
                throw new AssertionError("absent request generated terrain");
            return chunk;
        }).thenCombine(move,(chunk,ok)->{
            if (!Bukkit.isPrimaryThread() || Thread.currentThread().getContextClassLoader()!=getClassLoader()
                    || Bukkit.getCurrentTick()<=start || !first.isCancelled() || !cancelled.isCancelled()
                    || !ok || redirects!=1 || p.getLocation().getX()!=-703.5
                    || chunk==null || chunk.getX()!=40 || chunk.getZ()!=40 || chunk.getWorld()!=w)
                throw new AssertionError("async shared chunk, owner or redirected destination");
            getLogger().info("WITNESS terrain owner redirect and shared chunk");
            return ok;
        }).thenCompose(ok->p.teleportAsync(new Location(w,11,64,0.5))).whenComplete((moved,error)->{
            if (error!=null || Boolean.TRUE.equals(moved) || !Bukkit.isPrimaryThread() || p.getLocation().getX()!=-703.5)
                getLogger().log(java.util.logging.Level.SEVERE,"WITNESS terrain failure",error);
            else getLogger().info("WITNESS terrain event cancelled");
        });
    }
    @EventHandler public void chat(io.papermc.paper.event.player.AsyncChatEvent e) {
        if (!e.isAsynchronous() || Bukkit.isPrimaryThread() || !e.viewers().contains(e.getPlayer()))
            throw new AssertionError("Paper chat thread/viewers");
        switch (e.signedMessage().message()) {
            case "soil-chat-muted" -> {
                if (!e.isCancelled()) throw new AssertionError("Lost legacy cancellation");
                getLogger().info("WITNESS paper saw muted");
            }
            case "soil-chat-paper" -> e.message(Component.text("Paper edited",NamedTextColor.GREEN));
            case "soil-chat-no-viewers" -> e.viewers().clear();
            case "soil-chat-large-paper","soil-chat-large-direct" -> {
                boolean direct=e.signedMessage().message().endsWith("-direct");
                if(direct)e.viewers().removeIf(v->v!=e.getPlayer());
                e.message(Component.text((direct?"Oversized direct ":"Oversized Paper ")+"x".repeat(65536)));
                getLogger().info("WITNESS solo large "+(direct?"direct":"Paper"));
            }
            case "soil-chat-solo-reset","soil-chat-solo-filter","soil-chat-bukkit-private","soil-chat-reopen" -> {
                if (e.viewers().size()!=1) throw new AssertionError("legacy restriction lost");
                if (e.signedMessage().message().equals("soil-chat-reopen")) e.viewers().add(Bukkit.getConsoleSender());
            }
            case "soil-chat-only-me" -> e.viewers().removeIf(a->a!=e.getPlayer());
            case "soil-chat-only-console" -> e.viewers().removeIf(a->a!=Bukkit.getConsoleSender());
            case "soil-chat-foreign" -> e.viewers().add(net.kyori.adventure.audience.Audience.empty());
            case "soil-chat-render-failure" -> e.renderer((source,display,body,viewer)->{
                // Fail after computing all player variants. No variant may
                // leak before the delivery plan has been accepted as a whole.
                if(viewer==Bukkit.getConsoleSender()) throw new IllegalArgumentException("fixture renderer");
                return Component.text("Incomplete audience");
            });
            case "soil-chat-render-null" -> e.renderer((source,display,body,viewer)->null);
            case "soil-chat-render-large" -> e.renderer((source,display,body,viewer)->Component.text("x".repeat(65536)));
            case "soil-chat-render" -> e.renderer((source,display,body,viewer)->{
                String name=viewer instanceof Player p?p.getName():"console";
                return Component.text("View-"+name+" ").append(body);
            });
            case "soil-chat-render-private" -> {
                e.viewers().removeIf(a->a!=e.getPlayer());
                e.renderer((source,display,body,viewer)->Component.text("Private "+source.getName()));
            }
            case "soil-chat-held" -> {
                e.viewers().removeIf(v->!(v instanceof Player p) || !p.getName().equals("SoilAudience"));
                if(e.viewers().size()!=1)throw new AssertionError("missing private recipient");
                e.renderer((source,display,body,viewer)->{
                    if(Bukkit.isPrimaryThread())throw new AssertionError("blocking on the owner");
                    var wait=new java.util.concurrent.CountDownLatch(1);
                    previousObserver=(Player)viewer;
                    replacement=wait;
                    try {
                        getLogger().info("WITNESS holding private renderer");
                        if(!wait.await(22,java.util.concurrent.TimeUnit.SECONDS))
                            throw new AssertionError("timed out waiting for the next connection");
                        getLogger().info("WITNESS private renderer resumed");
                        return Component.text("Previous session only");
                    } catch(InterruptedException ex) {
                        Thread.currentThread().interrupt();
                        throw new AssertionError("interrupted renderer",ex);
                    } finally { replacement=null;previousObserver=null; }
                });
            }
            case "soil-chat-paper-muted" -> e.setCancelled(true);
        }
    }
    @EventHandler public void join(PlayerJoinEvent e) {
        var p=e.getPlayer();
        var wait=replacement;
        if(wait!=null && p.getName().equals("SoilAudience")){
            try {
                Player old=previousObserver;
                String key="soil.test.reconnected";
                var attachment=p.addAttachment(this,key,true);
                try {
                    if(old==null || old==p || old.isOnline() || !old.getUniqueId().equals(p.getUniqueId())
                            || !p.hasPermission(key) || !p.isPermissionSet(key)
                            || old.hasPermission(key) || old.isPermissionSet(key))
                        throw new AssertionError("stale permission wrapper");
                    getLogger().info("WITNESS previous observer permissions retired");
                } finally { attachment.remove(); }
                getLogger().info("WITNESS replacement observer joined");
            } finally { wait.countDown(); }
        }
        p.sendMessage(Component.text("WITNESS adventure " + p.getName(), NamedTextColor.GREEN));
        p.getScheduler().run(this, task -> {
            if (!Bukkit.isPrimaryThread()) throw new AssertionError("entity scheduler");
            p.sendActionBar(Component.text("WITNESS actionbar"));
            getLogger().info("WITNESS entity " + p.getName());
        }, null);
    }
}

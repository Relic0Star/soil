package check.boot;

import io.papermc.paper.plugin.bootstrap.*;
import java.util.concurrent.Executors;
import java.util.logging.Level;
import org.bukkit.Bukkit;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.java.JavaPlugin;

/** Exercise rollback both before and after JavaPlugin has registered with its loader. */
public final class FailingLoad extends JavaPlugin {
    public static final class Bootstrap implements PluginBootstrap {
        @Override public void bootstrap(BootstrapContext context) { fail("bootstrap"); }
    }
    public FailingLoad() {
        Bukkit.getServicesManager().register(Runnable.class,()->{},this,ServicePriority.Normal);
        fail("constructor");
    }
    private static void fail(String phase) {
        var worker=Executors.newSingleThreadExecutor();
        worker.execute(()->{});
        // Expose the exact pool to the test without relying on thread names or timing.
        Bukkit.getLogger().log(Level.INFO,"failure fixture "+phase,worker);
        throw new IllegalStateException("intentional "+phase+" failure");
    }
    @Override public void onDisable() { Bukkit.getLogger().info("failure fixture disabled"); }
}

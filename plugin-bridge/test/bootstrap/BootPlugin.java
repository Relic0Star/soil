package check.boot;

import java.util.concurrent.*;
import org.bukkit.Bukkit;
import org.bukkit.plugin.java.JavaPlugin;

public final class BootPlugin extends JavaPlugin {
    private final String value;
    private ExecutorService worker;
    public BootPlugin(String value) { this.value=value; }
    public void onEnable() {
        if (!value.equals("constructed") || !Bukkit.getPluginManager().isPluginEnabled("SoilWelcome"))
            throw new AssertionError("Dependency not ready");
        worker=Executors.newSingleThreadExecutor();
        try {
            if (worker.submit(Bukkit::isPrimaryThread).get(4,TimeUnit.SECONDS)) throw new AssertionError("Not a worker");
        } catch(Exception e) { throw new IllegalStateException(e); }
    }
    // The bridge must reclaim a pool even if the plugin omits its own shutdown.
    public ExecutorService worker() { return worker; }
}

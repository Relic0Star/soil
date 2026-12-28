package check.broken;

import org.bukkit.plugin.java.JavaPlugin;

public final class Broken extends JavaPlugin {
    @Override public void onEnable() {
        getServer().getScheduler().runTask(this, () -> getLogger().severe("WITNESS leaked"));
        throw new IllegalStateException("intentional fixture failure");
    }
    @Override public void onDisable() {
        getLogger().info("WITNESS rolled back");
    }
}

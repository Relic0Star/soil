package check.boot;

import io.papermc.paper.plugin.bootstrap.*;
import java.nio.file.Files;
import org.bukkit.plugin.java.JavaPlugin;

public final class Bootstrap implements PluginBootstrap {
    private BootstrapContext previous;
    @Override public void bootstrap(BootstrapContext context) {
        if (!"SoilBootstrap".equals(context.getConfiguration().getName()) ||
                !context.getDataDirectory().getFileName().toString().equals("SoilBootstrap") ||
                !Files.isRegularFile(context.getPluginSource())) throw new AssertionError("Bootstrap metadata");
        previous=context;
    }
    @Override public JavaPlugin createPlugin(PluginProviderContext context) {
        if (previous==null || !previous.getPluginSource().equals(context.getPluginSource()))
            throw new AssertionError("Wrong bootstrap order");
        return new BootPlugin("constructed");
    }
}

package example.placeholders;

import dev.soil.api.Soil;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.logging.Level;
import me.clip.placeholderapi.PlaceholderAPIPlugin;
import me.clip.placeholderapi.expansion.PlaceholderExpansion;
import org.bukkit.OfflinePlayer;
import org.bukkit.plugin.java.JavaPlugin;

/** A display-only, administrator-defined view of online permission checks. */
public final class SoilPlaceholders extends JavaPlugin {
    private Expansion expansion;
    @Override public void onEnable() {
        var manager=PlaceholderAPIPlugin.getInstance().getLocalExpansionManager();
        if (manager.getExpansion("soil")!=null)
            throw new IllegalStateException("Placeholder identifier 'soil' is already in use");
        var endpoint=Soil.plugin(this);
        try {
            var rules=new Rules(Rules.read(getDataFolder().toPath()),endpoint::hasPermission,
                    failure->getLogger().log(Level.WARNING,"Soil permission lookup failed, displaying false",failure));
            expansion=new Expansion(rules);
            if (!expansion.register() || manager.getExpansion("soil")!=expansion)
                throw new IllegalStateException("Unable to register the soil expansion");
            getLogger().info("Soil placeholders active, aliases="+rules.size());
        } catch (IOException failure) {
            throw new UncheckedIOException("Cannot load SoilPlaceholders/permissions.properties",failure);
        }
    }
    @Override public void onDisable() {
        var current=expansion;
        expansion=null;
        if (current==null) return;
        current.rules.close();
        var api=PlaceholderAPIPlugin.getInstance();
        if (api!=null && api.getLocalExpansionManager().getExpansion("soil")==current) {
            if (!current.unregister()) getLogger().warning("Could not remove disabled soil expansion");
            else getLogger().info("Soil placeholders unregistered");
        }
    }
    private static final class Expansion extends PlaceholderExpansion {
        private final Rules rules;
        Expansion(Rules rules) { this.rules=rules; }
        @Override public String getIdentifier() { return "soil"; }
        @Override public String getAuthor() { return "Soil"; }
        @Override public String getVersion() { return "1.0.0"; }
        @Override public boolean persist() { return true; }
        @Override public String onRequest(OfflinePlayer player,String params) {
            return rules.display(params,()->player!=null&&player.isOnline()?player.getUniqueId():null);
        }
    }
}

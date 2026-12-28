package example.where.plugin;

import dev.soil.api.Soil;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;

/** Only the sender can request their position. All state below belongs to the server thread. */
public final class WherePlugin extends JavaPlugin implements Listener {
    private final Map<UUID,Long> pending = new HashMap<>();
    private long serial;
    private Soil.Endpoint port;

    @Override public void onEnable() {
        port = Soil.plugin(this);
        Bukkit.getPluginManager().registerEvents(this, this);
        port.listen("v1/current", (sender, data) -> {
            if (!sender.equals("mod:soilwhere") || data.length != 24) return new byte[]{0};
            ByteBuffer in = ByteBuffer.wrap(data);
            UUID id = new UUID(in.getLong(), in.getLong());
            boolean current = Long.valueOf(in.getLong()).equals(pending.get(id));
            return new byte[]{(byte)(current ? 1 : 0)};
        });
    }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player) || args.length != 0) {
            sender.sendMessage("Use /soilwhere in game without arguments.");
            return true;
        }
        UUID id = player.getUniqueId();
        long ticket = ++serial;
        if (pending.putIfAbsent(id, ticket) != null) {
            player.sendMessage("SoilWhere busy");
            return true;
        }
        byte[] request = ByteBuffer.allocate(24).putLong(id.getMostSignificantBits())
                .putLong(id.getLeastSignificantBits()).putLong(ticket).array();
        // No join() or get(). The mod calls back to v1/current during processing.
        port.request("mod:soilwhere/v1/position", request).whenComplete((reply, error) -> {
            if (!pending.remove(id, ticket) || !isEnabled()) return;
            Player target = Bukkit.getPlayer(id);
            if (target == null) return;
            if (error != null) {
                target.sendMessage("SoilWhere unavailable");
                getLogger().warning("Position request failed: " + error);
            } else if (reply.length == 0 || !target.hasPermission("soilwhere.position")) {
                target.sendMessage("SoilWhere denied");
            } else {
                target.sendMessage("SoilWhere " + new String(reply, StandardCharsets.UTF_8));
            }
        });
        return true;
    }

    @EventHandler public void onQuit(PlayerQuitEvent event) { pending.remove(event.getPlayer().getUniqueId()); }
    @Override public void onDisable() { pending.clear(); }
}

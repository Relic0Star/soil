package example.where.mod;

import dev.soil.api.Soil;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.server.ServerStartingEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.server.permission.PermissionAPI;
import net.minecraftforge.server.permission.events.PermissionGatherEvent;
import net.minecraftforge.server.permission.nodes.PermissionNode;
import net.minecraftforge.server.permission.nodes.PermissionTypes;

@Mod("soilwhere")
public final class WhereMod {
    // Only an online player's own coordinates are exposed. No offline permission is granted.
    private static final PermissionNode<Boolean> POSITION = new PermissionNode<>(
            "soilwhere", "position", PermissionTypes.BOOLEAN, (player, id, context) -> player != null);

    public WhereMod() { MinecraftForge.EVENT_BUS.register(this); }

    @SubscribeEvent public void gather(PermissionGatherEvent.Nodes event) {
        event.addNodes(POSITION);
    }

    @SubscribeEvent public void starting(ServerStartingEvent event) {
        var server = event.getServer();
        var port = Soil.mod("soilwhere");
        port.listen("v1/position", (sender, data) -> {
            if (!sender.equals("plugin:soilwhere") || data.length != 24) return new byte[0];
            ByteBuffer in = ByteBuffer.wrap(data);
            UUID id = new UUID(in.getLong(), in.getLong());
            byte[] reply = port.call("plugin:soilwhere/v1/current", data);
            if (reply.length != 1 || reply[0] != 1) return new byte[0];
            var player = server.getPlayerList().getPlayer(id);
            if (player == null || !PermissionAPI.getPermission(player, POSITION)
                    || !port.hasPermission(id, POSITION.getNodeName())) return new byte[0];
            var pos = player.blockPosition();
            String line = player.serverLevel().dimension().location() + " "
                    + pos.getX() + " " + pos.getY() + " " + pos.getZ();
            return line.getBytes(StandardCharsets.UTF_8);
        });
    }
}

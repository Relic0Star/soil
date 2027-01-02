package net.minecraft.server;

import java.util.List;
import java.util.UUID;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;

public final class MinecraftServer {
    private final Thread owner = Thread.currentThread();
    public final ServerLevel level = new ServerLevel();
    public ServerPlayer player = new ServerPlayer(this, level);
    private final PlayerList list = new PlayerList();

    public Thread getRunningThread() { return owner; }
    public ServerLevel getLevel(ResourceKey<Level> key) { return level.dimension().equals(key) ? level : null; }
    public PlayerList getPlayerList() { return list; }

    public final class PlayerList {
        public ServerPlayer getPlayer(UUID id) { return player.getUUID().equals(id) ? player : null; }
        public List<ServerPlayer> getPlayers() { return List.of(player); }
    }
}

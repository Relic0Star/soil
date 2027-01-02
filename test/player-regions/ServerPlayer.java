package net.minecraft.server.level;

import java.util.UUID;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;

public final class ServerPlayer implements dev.regionforge.mixin.EntityStateAccess {
    private final UUID id = new UUID(0L, 1L);
    private ServerLevel level;
    private ChunkPos pos = new ChunkPos(0, 0);
    public ServerGamePacketListenerImpl connection = new ServerGamePacketListenerImpl(this);
    private final MinecraftServer host;
    public Runnable onAlive, onUUID, onServer, onPosition, onDisconnectCheck;

    public ServerPlayer(MinecraftServer host, ServerLevel level) {
        this.host = host;
        this.level = level;
    }
    public boolean removed, dead;
    public boolean isRemoved() { return removed; }
    public boolean hasDisconnected() {
        var callback = onDisconnectCheck;
        onDisconnectCheck = null;
        if (callback != null) callback.run();
        return connection == null;
    }
    public void moveTo(ServerLevel target) { level = target; }
    public ServerLevel serverLevel() { return level; }
    public Level level() { return level; }

    public void move(int x, int z) { pos = new ChunkPos(x, z); }

    public ChunkPos regionforge$rawChunkPosition() { return pos; }
    public Level regionforge$rawLevel() { return level; }

    public ChunkPos chunkPosition() {
        var callback = onPosition;
        onPosition = null;
        if (callback != null) callback.run();
        return pos;
    }

    public UUID getUUID() {
        var callback = onUUID;
        onUUID = null;
        if (callback != null) callback.run();
        return id;
    }

    public boolean isAlive() {
        var callback = onAlive;
        onAlive = null;
        if (callback != null) callback.run();
        return !dead;
    }

    public MinecraftServer getServer() {
        var callback = onServer;
        onServer = null;
        if (callback != null) callback.run();
        return host;
    }
}

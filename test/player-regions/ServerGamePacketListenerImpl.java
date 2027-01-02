package net.minecraft.server.network;

import net.minecraft.server.level.ServerPlayer;

public final class ServerGamePacketListenerImpl {
    public ServerPlayer player;
    public boolean accepting = true;
    public final Connection connection = new Connection();

    public ServerGamePacketListenerImpl(ServerPlayer player) { this.player = player; }
    public boolean isAcceptingMessages() { return accepting; }

    public final class Connection {
        public ServerGamePacketListenerImpl getPacketListener() { return ServerGamePacketListenerImpl.this; }
    }
}

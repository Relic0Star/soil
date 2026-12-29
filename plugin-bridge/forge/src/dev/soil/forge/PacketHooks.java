package dev.soil.forge;

import dev.soil.contract.Bridge;
import java.util.*;
import net.minecraft.network.chat.*;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;

/** Per dedicated-server lifetime. Do not touch a world from the network thread. */
public final class PacketHooks {
    private static volatile PacketHooks current;
    private final ForgeHost host;
    private final Bridge runtime;
    private final boolean protect;
    private final Map<UUID,Integer> corrections=new HashMap<>();
    private final Map<UUID,ServerGamePacketListenerImpl> sessions=new java.util.concurrent.ConcurrentHashMap<>();
    private PacketHooks(ForgeHost host,Bridge runtime) {
        this.host=host;
        this.runtime=runtime;
        this.protect=runtime.loginProtection();
    }
    static void start(ForgeHost host,Bridge runtime) { current=new PacketHooks(host,runtime); }
    static void stop() { current=null; }
    static void enter(ServerPlayer player) {
        var hooks=current;
        if (hooks!=null && hooks.protect) hooks.sessions.put(player.getUUID(),player.connection);
    }
    static boolean leave(ServerPlayer player) {
        var hooks=current;
        if (hooks==null || !hooks.protect) return true;
        var id=player.getUUID();
        if (!hooks.sessions.remove(id,player.connection)) return false;
        hooks.corrections.remove(id);
        return true;
    }
    private static final ResourceKey<ChatType> FORMATTED=ResourceKey.create(Registries.CHAT_TYPE,
            new ResourceLocation("soilplugins","formatted"));
    public static void broadcast(net.minecraft.server.players.PlayerList players,PlayerChatMessage message,
            ServerPlayer player,ChatType.Bound type) {
        var hooks=current;
        if (hooks!=null && hooks.runtime.primaryChat()) {
            if (!hooks.host.primary() || hooks.host.server.getPlayerList()!=players ||
                    players.getPlayer(player.getUUID())!=player || hooks.runtime.locked(player.getUUID())) return;
            try {
                var chat=hooks.runtime.chat(player.getUUID(),message.signedContent(),
                        Component.Serializer.toJson(message.decoratedContent()));
                if (chat.cancelled()) return;
                if (chat.message()!=null) message=message.withUnsignedContent(
                        Objects.requireNonNull(Component.Serializer.fromJson(chat.message())));
                if (chat.formatted()) type=ChatType.bind(FORMATTED,player);
                else if (chat.display()!=null) type=ChatType.bind(ChatType.CHAT,player.level().registryAccess(),
                        Objects.requireNonNull(Component.Serializer.fromJson(chat.display())));
            } catch (RuntimeException | LinkageError failure) {
                org.slf4j.LoggerFactory.getLogger("SoilPlugins").error("Unable to process chat on the server thread",failure);
                return;
            }
        }
        // Preserve the signed body, filter mask and the native delivery path.
        players.broadcastChatMessage(message,player,type);
    }
    public static boolean restricted(ServerGamePacketListenerImpl listener) {
        var hooks=current;
        if (hooks==null || !hooks.protect) return false;
        // This check may be reached by Netty before vanilla resubmits a packet.
        // The gate consults the published connection identity and AuthMe cache only.
        var player=listener.player;
        return player==null || hooks.sessions.get(player.getUUID())!=listener || hooks.runtime.locked(player.getUUID());
    }
    public static net.minecraft.network.protocol.Packet<?> inventory(ServerGamePacketListenerImpl listener,
            net.minecraft.network.protocol.Packet<?> packet) {
        var hooks=current;
        if (hooks==null || !hooks.protect) return packet;
        var empty=net.minecraft.world.item.ItemStack.EMPTY;
        if (packet instanceof net.minecraft.network.protocol.game.ClientboundContainerSetContentPacket p && restricted(listener))
            return new net.minecraft.network.protocol.game.ClientboundContainerSetContentPacket(p.getContainerId(),p.getStateId(),
                    net.minecraft.core.NonNullList.withSize(p.getItems().size(),empty),empty);
        if (packet instanceof net.minecraft.network.protocol.game.ClientboundContainerSetSlotPacket p && restricted(listener))
            return new net.minecraft.network.protocol.game.ClientboundContainerSetSlotPacket(p.getContainerId(),p.getStateId(),p.getSlot(),empty);
        return packet;
    }
    public static boolean move(ServerGamePacketListenerImpl listener,ServerboundMovePlayerPacket packet) {
        var hooks=current;
        if (hooks==null || !hooks.host.primary()) return false;
        return hooks.handle(listener,listener.player,packet);
    }
    private boolean handle(ServerGamePacketListenerImpl listener,ServerPlayer p,ServerboundMovePlayerPacket packet) {
        if (p==null || p.getServer()!=host.server || (!protect && !runtime.movementListener())) return false;
        double x=packet.getX(p.getX()),y=packet.getY(p.getY()),z=packet.getZ(p.getZ());
        float yaw=packet.getYRot(p.getYRot()),pitch=packet.getXRot(p.getXRot());
        if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z) ||
                !Float.isFinite(yaw) || !Float.isFinite(pitch)) return false; // vanilla disconnect
        UUID id=p.getUUID();
        if (protect && sessions.get(id)!=listener) return true;
        boolean locked=protect && runtime.locked(id);
        if (locked) {
            if (x!=p.getX() || y!=p.getY() || z!=p.getZ()) {
                int tick=host.tick();
                if (!Objects.equals(corrections.put(id,tick),tick))
                    listener.teleport(p.getX(),p.getY(),p.getZ(),p.getYRot(),p.getXRot());
            }
            return true;
        }
        if (!runtime.movementListener() || p.isPassenger() || !p.isAlive()) return false;
        if (x==p.getX() && y==p.getY() && z==p.getZ() && yaw==p.getYRot() && pitch==p.getXRot()) return false;
        var key=ForgeHost.key(p.serverLevel());
        var from=new Bridge.Position(key,p.getX(),p.getY(),p.getZ(),p.getYRot(),p.getXRot());
        var to=new Bridge.Position(key,x,y,z,yaw,pitch);
        var result=runtime.moving(id,from,to);
        if (p.connection!=listener || p.getX()!=from.x() || p.getY()!=from.y() || p.getZ()!=from.z() ||
                !ForgeHost.key(p.serverLevel()).equals(key)) return true; // the listener already moved the player
        if (result==null) return false;
        host.teleport(id,result);
        return true;
    }
}

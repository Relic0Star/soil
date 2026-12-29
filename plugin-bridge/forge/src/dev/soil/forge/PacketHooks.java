package dev.soil.forge;

import dev.soil.contract.Bridge;
import java.util.concurrent.CompletableFuture;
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
        if (hooks!=null) hooks.sessions.put(player.getUUID(),player.connection);
    }
    static boolean leave(ServerPlayer player) {
        var hooks=current;
        if (hooks==null) return true;
        var id=player.getUUID();
        if (!hooks.sessions.remove(id,player.connection)) return !hooks.protect && !hooks.sessions.containsKey(id);
        hooks.corrections.remove(id);
        return true;
    }
    static final ResourceKey<ChatType> FORMATTED=ResourceKey.create(Registries.CHAT_TYPE,
            new ResourceLocation("soilplugins","formatted"));
    // Bind to the exact decorator future already carried through Forge's
    // chat chain. Identical messages and out-of-order completions cannot
    // take one another's viewers. No text-keyed queue or timeout is needed.
    private static final class Prepared extends CompletableFuture<Component> {
        final PacketHooks owner;
        final ServerGamePacketListenerImpl source;
        final Map<UUID,ServerGamePacketListenerImpl> online;
        final String raw;
        volatile Bridge.Chat result;
        Prepared(PacketHooks owner,ServerPlayer player,String raw) {
            this.owner=owner;
            source=player.connection;
            online=Map.copyOf(owner.sessions);
            this.raw=raw;
        }
    }
    public static CompletableFuture<Component> decorate(ChatDecorator decorator,ServerPlayer player,Component input) {
        var hooks=current;
        if (hooks==null || hooks.runtime.primaryChat()) return decorator.decorate(player,input);
        var id=player.getUUID();
        var prepared=new Prepared(hooks,player,input.getString());
        var original=decorator.decorate(player,input);
        original.whenCompleteAsync((content,error)->{
            if (error!=null) { prepared.completeExceptionally(error);return; }
            if (content==null || current!=hooks || hooks.sessions.get(id)!=prepared.source ||
                    prepared.online.get(id)!=prepared.source || hooks.runtime.locked(id)) {
                prepared.complete(null);
                return;
            }
            var answer=hooks.runtime.chat(id,prepared.raw,Component.Serializer.toJson(content));
            prepared.result=answer;
            prepared.complete(answer.cancelled()?null:content);
        },net.minecraft.Util.backgroundExecutor()).exceptionally(error->{
            prepared.completeExceptionally(error);
            return null;
        });
        return prepared;
    }

    public static void broadcast(net.minecraft.server.players.PlayerList players,PlayerChatMessage message,
            ServerPlayer player,ChatType.Bound type,CompletableFuture<?> decoration) {
        var hooks=current;
        if (hooks==null) {
            if (!(decoration instanceof Prepared)) players.broadcastChatMessage(message,player,type);
            return;
        }
        var id=player.getUUID();
        if (!hooks.host.primary() || hooks.host.server.getPlayerList()!=players ||
                players.getPlayer(id)!=player || hooks.sessions.get(id)!=player.connection ||
                hooks.runtime.locked(id)) return;
        try {
            Bridge.Chat chat;
            Map<UUID,ServerGamePacketListenerImpl> online;
            if (decoration instanceof Prepared ready) {
                if (ready.owner!=hooks || ready.source!=player.connection || ready.result==null ||
                        !ready.raw.equals(message.signedContent())) return;
                chat=ready.result;
                online=ready.online;
            } else if (hooks.runtime.primaryChat()) {
                online=Map.copyOf(hooks.sessions);
                chat=hooks.runtime.chat(id,message.signedContent(),Component.Serializer.toJson(message.decoratedContent()));
            } else return;
            if (chat.cancelled() || current!=hooks || players.getPlayer(id)!=player || hooks.runtime.locked(id)) return;
            if (chat.message()!=null) message=message.withUnsignedContent(
                    Objects.requireNonNull(Component.Serializer.fromJson(chat.message())));
            if (chat.formatted()) type=ChatType.bind(FORMATTED,player);
            else if (chat.display()!=null) type=ChatType.bind(ChatType.CHAT,player.level().registryAccess(),
                    Objects.requireNonNull(Component.Serializer.fromJson(chat.display())));
            ChatDelivery.send(players,message,player,type,chat.targets(),online);
        } catch (RuntimeException | LinkageError failure) {
            org.slf4j.LoggerFactory.getLogger("SoilPlugins").error("Unable to deliver plugin chat",failure);
        }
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

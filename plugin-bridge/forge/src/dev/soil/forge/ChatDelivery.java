package dev.soil.forge;

import dev.soil.contract.Bridge;
import java.util.*;
import net.minecraft.network.chat.*;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.server.players.PlayerList;

/**
 * Keep PlayerList's trust check, filter predicate, outgoing message type and
 * chat acknowledgement path. A private audience only narrows native delivery.
 * Components are parsed before any recipient can see the message.
 */
public final class ChatDelivery {
    /** Applied together with both required delivery redirects. */
    public interface Boundary {}
    private record Line(Component rendered) {
        static Line parse(Bridge.ChatView view) {
            return new Line(view.rendered()==null ? null :
                    Objects.requireNonNull(Component.Serializer.fromJson(view.rendered())));
        }
    }
    private record Frame(PlayerChatMessage message,ChatType.Bound formatted,
                         Map<ServerGamePacketListenerImpl,Line> recipients,Line console) {}
    private static final ThreadLocal<Frame> ACTIVE=new ThreadLocal<>();
    private ChatDelivery() {}

    static void send(PlayerList players,PlayerChatMessage message,ServerPlayer source,ChatType.Bound type,
                     Bridge.ChatTargets selection,Map<UUID,ServerGamePacketListenerImpl> connections) {
        if (selection==null) {
            players.broadcastChatMessage(message,source,type);
            return;
        }
        if (!((Object)players instanceof Boundary))
            throw new IllegalStateException("Audience delivery hooks unavailable");
        var recipients=new IdentityHashMap<ServerGamePacketListenerImpl,Line>();
        for (var entry:selection.players().entrySet()) {
            var connection=connections.get(entry.getKey());
            var current=players.getPlayer(entry.getKey());
            if (connection!=null && current!=null && current.connection==connection && connection.player==current)
                recipients.put(connection,Line.parse(entry.getValue()));
        }
        var console=selection.console()==null ? null : Line.parse(selection.console());
        if (console==null && recipients.isEmpty()) return;
        var frame=new Frame(message,ChatType.bind(PacketHooks.FORMATTED,source),recipients,console);
        var prior=ACTIVE.get();
        ACTIVE.set(frame);
        try { players.broadcastChatMessage(message,source,type); }
        finally { if (prior==null) ACTIVE.remove(); else ACTIVE.set(prior); }
    }
    public static void log(MinecraftServer server,Component content,ChatType.Bound type,String trust,
                           PlayerChatMessage original) {
        var frame=ACTIVE.get();
        if (frame==null || frame.message!=original) { server.logChatMessage(content,type,trust);return; }
        if (frame.console==null) return;
        if (frame.console.rendered==null) server.logChatMessage(content,type,trust);
        else server.logChatMessage(frame.console.rendered,frame.formatted,trust);
    }
    public static void deliver(ServerPlayer target,OutgoingChatMessage outgoing,boolean filter,
                               ChatType.Bound type,PlayerChatMessage original) {
        var frame=ACTIVE.get();
        if (frame==null || frame.message!=original) { target.sendChatMessage(outgoing,filter,type);return; }
        var line=frame.recipients.get(target.connection);
        if (line==null || target.connection.player!=target) return;
        if (filter && !original.filterMask().isEmpty()) {
            // A viewer-specific, unsigned replacement could reveal text
            // hidden by the native mask. Keep the original signed body.
            target.sendChatMessage(OutgoingChatMessage.create(original.removeUnsignedContent()),true,type);
        } else if (line.rendered==null) target.sendChatMessage(outgoing,filter,type);
        else target.sendChatMessage(OutgoingChatMessage.create(original.withUnsignedContent(line.rendered)),
                filter,frame.formatted);
    }
}

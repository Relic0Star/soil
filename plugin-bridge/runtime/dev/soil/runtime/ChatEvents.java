package dev.soil.runtime;

import dev.soil.contract.Bridge.Chat;
import io.papermc.paper.chat.ChatRenderer;
import io.papermc.paper.event.player.AsyncChatEvent;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import net.kyori.adventure.audience.Audience;
import net.kyori.adventure.chat.SignedMessage;
import net.kyori.adventure.text.serializer.gson.GsonComponentSerializer;
import org.bukkit.event.player.AsyncPlayerChatEvent;

/**
 * The Forge decorator may run on a chat worker. Only use published sessions.
 * Let Minecraft deliver, sign and filter messages. Never broadcast fallback text
 * to a wider audience than the listeners selected.
 */
final class ChatEvents {
    private static final Chat KEEP=new Chat(false,null), DROP=new Chat(true,null);
    private final PluginRuntime runtime;
    private final AtomicBoolean warned=new AtomicBoolean();
    ChatEvents(PluginRuntime runtime) { this.runtime=runtime; }
    private Chat unsupported() {
        if (warned.compareAndSet(false,true))
            PluginAccess.LOG.warning("Chat blocked because a listener requested custom formatting or recipients. "+
                    "The Forge chat decorator can replace the message only.");
        return DROP;
    }
    Chat process(UUID id,String raw,String decorated) {
        boolean bukkit=Events.listening(AsyncPlayerChatEvent.getHandlerList());
        boolean paper=Events.listening(AsyncChatEvent.getHandlerList());
        if (!bukkit && !paper) return KEEP;
        var player=runtime.api.current(id);
        if (player==null || !player.isOnline()) return DROP;
        boolean async=!runtime.primary();
        var players=new LinkedHashSet<>(runtime.api.players());
        var original=GsonComponentSerializer.gson().deserialize(decorated);
        var message=original;
        boolean cancelled=false, restricted=false;
        if (bukkit) {
            var old=new AsyncPlayerChatEvent(async,player,raw,new LinkedHashSet<>(players));
            var format=old.getFormat();
            runtime.callEvent(old);
            cancelled=old.isCancelled();
            restricted=!old.getRecipients().equals(players) || !format.equals(old.getFormat());
            if (!raw.equals(old.getMessage())) message=Messages.legacy(old.getMessage());
        }
        if (paper) {
            var viewers=new LinkedHashSet<Audience>(players);
            viewers.add(runtime.api.console());
            var renderer=ChatRenderer.defaultRenderer();
            // ServerChatEvent only exposes text and decoration, no message signature.
            var event=new AsyncChatEvent(async,player,new LinkedHashSet<>(viewers),renderer,
                    message,original,SignedMessage.system(raw,original));
            event.setCancelled(cancelled);
            runtime.callEvent(event);
            cancelled=event.isCancelled();
            restricted|=!event.viewers().equals(viewers) || event.renderer()!=renderer;
            message=event.message();
        }
        if (cancelled || !player.isOnline() || runtime.api.current(id)!=player) return DROP;
        if (restricted) return unsupported();
        return message.equals(original) ? KEEP : new Chat(false,Messages.json(message));
    }
}

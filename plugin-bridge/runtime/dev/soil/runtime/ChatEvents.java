package dev.soil.runtime;

import dev.soil.contract.Bridge.Chat;
import dev.soil.contract.Bridge.ChatView;
import dev.soil.contract.Bridge.ChatTargets;
import io.papermc.paper.chat.ChatRenderer;
import io.papermc.paper.event.player.AsyncChatEvent;
import java.nio.charset.StandardCharsets;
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
    private static final int MAX_COMPONENT=65535, MAX_FORMATTED=16384;
    private static final Chat KEEP=new Chat(false,null), DROP=new Chat(true,null);
    private final PluginRuntime runtime;
    private final ThreadLocal<Boolean> reading=new ThreadLocal<>();
    private final AtomicBoolean warned=new AtomicBoolean(), rendererWarned=new AtomicBoolean();
    ChatEvents(PluginRuntime runtime) { this.runtime=runtime; }
    boolean reading() { return reading.get()!=null; }
    private void notifyListeners(org.bukkit.event.Event event) {
        if (!event.isAsynchronous() || reading()) { runtime.callEvent(event);return; }
        reading.set(true);
        try { runtime.callEvent(event); }
        finally { reading.remove(); }
    }
    private Chat unsupported() {
        if (warned.compareAndSet(false,true))
            PluginAccess.LOG.warning("Chat blocked because a listener requested an unsupported audience or format.");
        return DROP;
    }
    // Count encoded JSON bytes, including multi-byte names and decorations.
    static int charge(int available,String json) {
        if (json.length()>MAX_COMPONENT || json.length()>available) return -1;
        int bytes=json.getBytes(StandardCharsets.UTF_8).length;
        return bytes>available ? -1 : available-bytes;
    }
    // Accept Bukkit's common two-argument formats and literal percent signs.
    // Reject unbounded width/precision, unknown directives and repeated bodies.
    static String format(String layout,String name,String body) {
        if (layout.length()>4096 || body.length()>MAX_FORMATTED) return null;
        var out=new StringBuilder();
        int next=1,bodies=0;
        for (int i=0;i<layout.length();i++) {
            char c=layout.charAt(i);
            if (c!='%') { out.append(c);continue; }
            if (++i>=layout.length()) return null;
            int index;
            if (layout.charAt(i)=='%') { out.append('%');continue; }
            if (layout.charAt(i)=='s') index=next++;
            else if (layout.startsWith("1$s",i) || layout.startsWith("2$s",i)) {
                index=layout.charAt(i)-'0';
                i+=2;
            } else return null;
            String part;
            if (index==1) part=name;
            else if (index==2 && ++bodies==1) part=body;
            else return null;
            if (part.length()>MAX_FORMATTED-out.length()) return null;
            out.append(part);
        }
        return bodies==1 && out.length()<=MAX_FORMATTED ? out.toString() : null;
    }
    // Final cardinality alone cannot tell an untouched broadcast from a listener
    // that selected just the sender while the server had only one player.
    private static final class Recipients<T> extends LinkedHashSet<T> {
        private boolean selected;
        Recipients(Collection<? extends T> values) { super(values);selected=false; }
        @Override public boolean removeIf(java.util.function.Predicate<? super T> test) {
            selected=true;
            return super.removeIf(test);
        }
        @Override public boolean retainAll(Collection<?> keep) { selected=true;return super.retainAll(keep); }
        @Override public boolean removeAll(Collection<?> drop) { selected=true;return super.removeAll(drop); }
        @Override public boolean remove(Object value) { selected=true;return super.remove(value); }
        // Reinsertion after iterator.remove() or clear() also pins the audience.
        @Override public boolean add(T value) {
            boolean added=super.add(value);
            if (added) selected=true;
            return added;
        }
    }
    // Listener sets are untrusted, even if an entry happens to have the same
    // UUID or equals() implementation as a current server-owned wrapper.
    static boolean subset(Collection<?> original,Collection<?> selected) {
        var ids=new IdentityHashMap<Object,Boolean>();
        for(var value:original) ids.put(value,true);
        for(var value:selected) if(value==null || ids.remove(value)==null) return false;
        return true;
    }
    private Chat shared(org.bukkit.entity.Player player,String layout,
                        net.kyori.adventure.text.Component original,net.kyori.adventure.text.Component message) {
        if (message instanceof net.kyori.adventure.text.TextComponent text && text.content().length()>MAX_COMPONENT)
            return unsupported();
        if (layout!=null) {
            if (layout.equals("<%1$s> %2$s") || layout.equals("<%s> %s")) {
                String name=player.getDisplayName();
                if (name.length()>MAX_COMPONENT) return unsupported();
                return new Chat(false,message.equals(original)?null:Messages.json(message),
                        name.equals(player.getName())?null:Messages.json(Messages.legacy(name)),false);
            }
            var serializer=net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer.legacySection();
            var rendered=format(layout,player.getDisplayName(),serializer.serialize(message));
            if (rendered==null) return unsupported();
            return new Chat(false,Messages.json(Messages.legacy(rendered)),null,true);
        }
        return message.equals(original) ? KEEP : new Chat(false,Messages.json(message));
    }
    Chat process(UUID id,String raw,String decorated) {
        boolean bukkit=Events.listening(AsyncPlayerChatEvent.getHandlerList());
        boolean paper=Events.listening(AsyncChatEvent.getHandlerList());
        if (!bukkit && !paper) return KEEP;
        var player=runtime.api.current(id);
        if (player==null || !player.isOnline()) return DROP;
        boolean async=!runtime.primary();
        var players=new LinkedHashSet<>(runtime.api.players());
        var console=runtime.api.console();
        var original=GsonComponentSerializer.gson().deserialize(decorated);
        var message=original;
        boolean cancelled=false,restricted=false;
        String layout=null;
        if (bukkit) {
            var input=new Recipients<>(players);
            var old=new AsyncPlayerChatEvent(async,player,raw,input);
            var format=old.getFormat();
            notifyListeners(old);
            cancelled=old.isCancelled();
            var recipients=new ArrayList<>(old.getRecipients());
            if (!subset(players,recipients)) return unsupported();
            restricted=input.selected || recipients.size()!=players.size();
            if (restricted) players=new LinkedHashSet<>(recipients);
            if ((runtime.primaryChat() && !async) || !format.equals(old.getFormat())) layout=old.getFormat();
            // The legacy setter stores null or arbitrarily large text verbatim.
            // Guard it before component conversion and the subsequent Paper event.
            String body=old.getMessage();
            if (body==null || body.length()>MAX_COMPONENT) return unsupported();
            if (!raw.equals(body)) message=Messages.legacy(body);
        }
        var viewers=new LinkedHashSet<Audience>(players);
        // The Bukkit recipient set contains players only. If a listener made
        // it private, do not silently copy that message to the console.
        if (!restricted) viewers.add(console);
        ChatRenderer custom=null;
        if (paper) {
            var renderer=ChatRenderer.defaultRenderer();
            var input=new Recipients<>(viewers);
            var event=new AsyncChatEvent(async,player,input,renderer,
                    message,original,SignedMessage.system(raw,original));
            event.setCancelled(cancelled);
            notifyListeners(event);
            cancelled=event.isCancelled();
            var selected=new ArrayList<>(event.viewers());
            if (!subset(viewers,selected)) return unsupported();
            restricted|=input.selected || selected.size()!=viewers.size();
            viewers=new LinkedHashSet<>(selected);
            if (event.renderer()!=renderer) custom=event.renderer();
            message=event.message();
        }
        if (cancelled || viewers.isEmpty() || !player.isOnline() || runtime.api.current(id)!=player) return DROP;
        var common=custom==null ? shared(player,layout,original,message) : KEEP;
        if (common.cancelled()) return common;
        // A shared edit and a display name are encoded by the same native
        // component codec as viewer-specific lines. Bound them before delivery.
        int available=1024*1024;
        if (common.message()!=null) available=charge(available,common.message());
        if (common.display()!=null) available=charge(available,common.display());
        if (available<0) return unsupported();
        if (!restricted && custom==null) return common;
        // Materialize all variants before native delivery starts. A broken
        // renderer must not cause a partial delivery or a public fallback.
        var routes=new LinkedHashMap<UUID,ChatView>();
        ChatView log=null;
        var sourceName=player.displayName();
        var plain=new ChatView(null);
        for (var viewer:viewers) {
            ChatView line=plain;
            if (custom!=null) {
                String text;
                try {
                    text=Messages.json(Objects.requireNonNull(custom.render(player,sourceName,message,viewer)));
                } catch (Throwable failure) {
                    PluginAccess.fatal(failure);
                    // Complete the decorator as a cancellation. An exceptional
                    // future would surface in the server's ordered chat chain.
                    if (rendererWarned.compareAndSet(false,true))
                        PluginAccess.LOG.warning("Chat blocked because a renderer failed ("+
                                failure.getClass().getSimpleName()+").");
                    return DROP;
                }
                available=charge(available,text);
                if (available<0) return unsupported();
                line=new ChatView(text);
            }
            if (viewer==console) log=line;
            else if (viewer instanceof org.bukkit.entity.Player target) {
                var uuid=target.getUniqueId();
                if (runtime.api.current(uuid)!=target || !target.isOnline()) continue;
                if (routes.put(uuid,line)!=null) return unsupported();
            } else return unsupported();
        }
        if ((routes.isEmpty() && log==null) || !player.isOnline() || runtime.api.current(id)!=player) return DROP;
        return new Chat(false,common.message(),common.display(),common.formatted(),new ChatTargets(routes,log));
    }
}

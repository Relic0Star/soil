package dev.soil.api;

import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;

/**
 * Shared 1.20.1 server API. Use the API JAR as compileOnly, never shade it.
 * An endpoint belongs to one plugin enable cycle or one mod server session.
 * Both sides are trusted server code. Channels are routing, not a sandbox.
 */
public final class Soil {
    public static final int API_VERSION=1;
    public static final int MAX_BYTES=65_536;
    public enum Decision { ALLOW, DENY, UNSET }
    /** Describes a live registration, without exposing the owner or listener. */
    public record Channel(String address,boolean deferred) {}
    /** A real player starting a left click or using a hand on a loaded block.
     * Registry keys include the namespace. No mutable item, capabilities, NBT
     * or game objects cross the boundary. An empty hand is minecraft:air, 0.
     * nativeOnly means Bukkit cannot represent the block or the held stack. */
    public record BlockClick(UUID player,String world,int x,int y,int z,String block,String face,
                             String item,int amount,boolean offHand,boolean rightClick,boolean nativeOnly) {}
    public enum BlockAction { BREAK, PLACE }
    /** Registry names only. after is null on BREAK and when a PLACE event
     * precedes the native write or no change is observable yet.
     * nativeOnly refers to the blocks, not the item held by the player. */
    public record BlockDelta(int x,int y,int z,String before,String after,boolean nativeOnly) {
        public BlockDelta { Objects.requireNonNull(before); }
    }
    /** One Forge player event. Repeated writes to a position share one delta,
     * in first-write order, from its original state to its last observed state. */
    public record BlockChange(UUID player,String world,BlockAction action,List<BlockDelta> blocks) {
        public BlockChange {
            Objects.requireNonNull(player);
            Objects.requireNonNull(world);
            Objects.requireNonNull(action);
            blocks=List.copyOf(blocks);
            if (blocks.isEmpty()) throw new IllegalArgumentException("No affected blocks");
            for (var block:blocks) if (action==BlockAction.BREAK && block.after()!=null)
                throw new IllegalArgumentException("Unexpected replacement for "+action);
        }
    }
    public enum PermissionKind { NATIVE, EXPORTED, MAPPED, UNRESOLVED }
    /** Startup routing information. This never asserts that a player is authorized. */
    public record PermissionLink(String plugin,String forge,PermissionKind kind) {}
    @FunctionalInterface public interface Handler {
        /** Runs on the server thread. sender is "mod:modid" or "plugin:lowercase-name". */
        byte[] handle(String sender,byte[] data) throws Exception;
    }
    @FunctionalInterface public interface AsyncHandler {
        /** Starts on the server thread and returns immediately. A worker may finish the reply.
         * The reply is copied at completion. Never mutate it after publication. */
        CompletionStage<byte[]> handle(String sender,byte[] data) throws Exception;
    }
    @FunctionalInterface public interface Subscription extends AutoCloseable {
        @Override void close();
    }
    public interface Endpoint {
        String address();
        /** Immutable channel snapshot. Server thread only. Registration can change after this call. */
        List<Channel> channels();
        /** Scalar Forge routes and configured aliases. Server thread only, no user data. */
        List<PermissionLink> permissionLinks();
        /** Registers address() + "/" + channel. Server thread only. */
        Subscription listen(String channel,Handler handler);
        /** For delayed replies, such as independent region jobs. Only request() may target these routes.
         * Replies return on a later server tick. Allow at most 30 seconds for the handler stage. */
        Subscription listenAsync(String channel,AsyncHandler handler);
        /** Invoke an endpoint immediately. Server thread only. No same-channel recursion. */
        byte[] call(String destination,byte[] data) throws Exception;
        /** From any thread. Completes on a later server tick. Never block the server on a future. */
        CompletableFuture<byte[]> request(String destination,byte[] data);
        /** Start on the server thread from the plugin that owns this player's active
         * chest menu. The same bounded request queue is used. Closing or replacing
         * the window cancels the reply, even if the same inventory is reopened.
         * This cannot undo work already started by the receiver. Recheck permissions
         * and any relevant slot contents before applying a successful reply. */
        default CompletableFuture<byte[]> requestForMenu(UUID player,String destination,byte[] data) {
            throw new UnsupportedOperationException("Menu-bound requests are unavailable");
        }
        /** Effective online player permission, including registered Forge boolean nodes and plugin permissions.
         * Server thread only. Offline players return false. */
        boolean hasPermission(UUID player,String node);
        /** From any thread. Resolves against the online player and current permission state at execution.
         * Uses the bounded request queue. Never wait for this future on the server thread. */
        CompletableFuture<Boolean> hasPermissionAsync(UUID player,String node);
        /** Explicit attachment or provider decision, independent of Bukkit's operator defaults. Server thread only. */
        Decision explicitPermission(UUID player,String node);
        /** Register an explicit permission source. DENY wins, UNSET defers to other sources.
         * Only called on the server thread. Never call hasPermission recursively from a provider. */
        Subscription permissions(PermissionSource source);
        /** Server thread only. A true result vetoes this click before Bukkit
         * dispatch, including clicks with native-only data. False defers to
         * the other rules and the game. This cannot grant permission, undo
         * an earlier denial, or intercept automation and unrelated writes.
         * Close on the server thread to unregister. */
        default Subscription denyBlockClicksWhen(Predicate<BlockClick> rule) {
            throw new UnsupportedOperationException("Block click rules are unavailable");
        }
        /** Server thread only. Veto a real player's Forge break or placement before
         * Bukkit mapping. True cancels the whole event, including secondary positions.
         * False only defers. This does not cover automation, explosions or direct world writes.
         * Inspect the snapshot without mutating the affected world or player. */
        default Subscription denyBlockChangesWhen(Predicate<BlockChange> rule) {
            throw new UnsupportedOperationException("Block change rules are unavailable");
        }
    }
    @FunctionalInterface public interface PermissionSource {
        Decision check(UUID player,String node);
    }
    /** Implemented once by the bridge runtime. */
    public interface Connector {
        Endpoint plugin(Object instance);
        Endpoint mod(String modId);
    }
    private static final AtomicReference<Connector> ACTIVE=new AtomicReference<>();
    private Soil() {}
    public static boolean available() { return ACTIVE.get()!=null; }
    public static Endpoint plugin(Object instance) { return active().plugin(Objects.requireNonNull(instance)); }
    public static Endpoint mod(String modId) { return active().mod(Objects.requireNonNull(modId)); }
    private static Connector active() {
        var value=ACTIVE.get();
        if (value==null) throw new IllegalStateException("Soil plugin bridge is not active");
        return value;
    }
    /** Runtime bootstrap only. A second server cannot replace the active connector. */
    public static Subscription attach(Connector connector) {
        Objects.requireNonNull(connector);
        if (!ACTIVE.compareAndSet(null,connector)) throw new IllegalStateException("Soil bridge is already active");
        return ()->ACTIVE.compareAndSet(connector,null);
    }
}

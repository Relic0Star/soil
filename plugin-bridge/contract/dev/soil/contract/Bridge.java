package dev.soil.contract;

import java.nio.file.Path;
import dev.soil.api.Soil.Decision;
import java.util.*;
import java.util.function.Consumer;

/**
 * Shared by Forge and a private, per-server Paper API class loader. No game
 * class, Bukkit type or remapped method appears in the boundary.
 */
public interface Bridge extends AutoCloseable {
    record Position(String world, double x, double y, double z, float yaw, float pitch) {}
    record User(UUID id, String name, boolean op, Position position, int ping, int level,
                double health, int food, String mode, String address) {}
    record Level(String key, String name, UUID id, long time, long dayTime, long seed,
                 int minHeight, int maxHeight, Position spawn, String difficulty) {}
    record ServerInfo(String motd, String address, int port, int capacity, int view, int simulation,
                      boolean online, boolean hardcore, String gameMode) {}
    record Sender(UUID player, Consumer<String> output, boolean admin) {}
    record Chat(boolean cancelled, String message) {}
    record Replaced(Position position,State state) {}
    record Placement(UUID player,List<Replaced> replaced,Position against,StackData stack,boolean offHand) {
        public Placement { replaced=List.copyOf(replaced); }
    }
    record BreakResult(boolean cancelled,int experience) {}
    /** Vanilla slot order, 0..35 storage, 36..39 armor and 40 offhand. */
    record Abilities(boolean flight,boolean flying,float walkingSpeed,float flyingSpeed) {}
    record State(String serialized,int light,boolean occluding,boolean correctTool,boolean ticking) {}
    record StackData(String key,int amount,String tag) {
        public static final StackData EMPTY=new StackData("minecraft:air",0,"");
    }
    record ItemDetails(String name,List<String> lore,Integer model,int damage,boolean unbreakable,int flags) {
        public static final ItemDetails EMPTY=new ItemDetails(null,List.of(),null,0,false,0);
        public ItemDetails { lore=List.copyOf(lore); }
    }
    interface Host {
        boolean primary();
        Path root();
        ServerInfo info();
        List<UUID> online();
        User user(UUID id);
        default boolean playedBefore(UUID id) { return false; }
        default String language(UUID id) { return "en_us"; }
        List<Level> levels();
        /** Keys of a server registry, with their structure type key where relevant. */
        default Map<String,String> registry(String path) { return Map.of(); }
        default Map<String,Set<String>> tags(String registry) { return Map.of(); }
        int tick();
        long[] tickTimes();
        void message(UUID id, String json, boolean overlay);
        void console(String text);
        void kick(UUID id, String json);
        void teleport(UUID id, Position target);
        void gameMode(UUID id, String mode);
        void health(UUID id, double value);
        void food(UUID id, int value);
        default Position bed(UUID id) { return null; }
        default Abilities abilities(UUID id) { return new Abilities(false,false,0.2F,0.1F); }
        default void abilities(UUID id,Abilities next) { throw new UnsupportedOperationException(); }
        default int selected(UUID id) { return 0; }
        default void selected(UUID id,int slot) { throw new UnsupportedOperationException(); }
        default StackData item(UUID id,int slot) { return StackData.EMPTY; }
        default void items(UUID id,Map<Integer,StackData> changes) { throw new UnsupportedOperationException(); }
        default void inventorySync(UUID id) { throw new UnsupportedOperationException(); }
        default ItemDetails details(String tag) { return ItemDetails.EMPTY; }
        default String applyDetails(String tag,ItemDetails meta) { throw new UnsupportedOperationException(); }
        void experience(UUID id, int value, boolean levels);
        void time(String world, long ticks);
        String block(Position pos);
        default State blockState(Position pos) { return state(block(pos)); }
        default Map<String,List<String>> properties(String block) { throw new UnsupportedOperationException(); }
        default int stateId(String state) { throw new UnsupportedOperationException(); }
        default byte[] tile(Position pos) { throw new UnsupportedOperationException(); }
        default boolean writeBlock(Position pos,String state,byte[] tag,boolean physics) { throw new UnsupportedOperationException(); }
        default boolean canPlace(Position pos,String state) { throw new UnsupportedOperationException(); }
        default void updateBlock(Position pos,boolean physics) { throw new UnsupportedOperationException(); }
        default byte[] binaryTag(String text) { throw new UnsupportedOperationException(); }
        default String textTag(byte[] binary) { throw new UnsupportedOperationException(); }
        default String fixKey(String type,String input,int version) { throw new UnsupportedOperationException(); }
        default byte[] fixNbt(String type,byte[] input,int version) { throw new UnsupportedOperationException(); }
        default State state(String key) { return new State(key,0,false,false,false); }
        default boolean setState(Position pos,String state,boolean physics) { return setBlock(pos,state,physics); }
        boolean setBlock(Position pos, String material, boolean physics);
        boolean loaded(Position pos);
        boolean dispatch(UUID id, String command);
        void commands(Set<String> labels);
        default void updateCommands(UUID player) {}
        default boolean loadedMod(String id) { return false; }
        /** UNSET if no such boolean Forge node exists. */
        default Decision forgePermission(UUID player,String node) { return Decision.UNSET; }
        default String permissionName(String node) { return node; }
        /** For a canonical Bukkit name, return the configured native alias, if any. */
        default String mappedPermission(String key) { return null; }
        default boolean forgeNode(String node) { return false; }
        /** True for native scalar nodes and configured aliases, including missing targets. */
        default boolean nativeRoute(String node) { return false; }
        default List<dev.soil.api.Soil.PermissionLink> permissionLinks() { return List.of(); }
        default String permissionTarget(String node) { return "-"; }
        default String permissionHandler() { return "unavailable"; }
    }
    void start(Host server) throws Exception;
    void ready();
    void tick(boolean start);
    boolean command(Sender source, String label, String[] args);
    boolean allowed(UUID id, boolean admin, String label);
    List<String> complete(Sender source, String label, String[] args);
    Set<String> labels();
    List<String> status();
    String preLogin(UUID id,String name,java.net.InetAddress address);
    String login(UUID id,java.net.InetAddress address);
    void joined(UUID id);
    void quit(UUID id);
    void changedWorld(UUID id, String from);
    void respawn(UUID id);
    boolean interestedInPlace();
    boolean place(Placement change);
    BreakResult breaking(UUID id,Position pos,int experience);
    boolean gameMode(UUID player,String mode);
    Chat commandLine(UUID id, String message);
    /** Null message keeps the unmodified native component, signatures and filtering intact. */
    Chat chat(UUID id,String raw,String decorated);
    Set<String> declaredPermissions();
    boolean pluginPermission(UUID player,String node);
    Decision explicitPermission(UUID player,String node);
    void close();
}

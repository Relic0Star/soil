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
    record Position(String world, double x, double y, double z, float yaw, float pitch) {
        public boolean validDestination() {
            return Double.isFinite(x) && Double.isFinite(y) && Double.isFinite(z) &&
                    Float.isFinite(yaw) && Float.isFinite(pitch) &&
                    Math.abs(x)<30_000_000 && Math.abs(z)<30_000_000 && Math.abs(y)<=20_000_000;
        }
    }
    record User(UUID id, String name, boolean op, Position position, int ping, int level,
                double health, int food, String mode, String address) {}
    record Level(String key, String name, UUID id, long time, long dayTime, long seed,
                 int minHeight, int maxHeight, Position spawn, String difficulty) {}
    record Vitals(double maxHealth,float saturation,float exhaustion,int fireTicks,int air,int maxAir,
                  float experience,int totalExperience,int playTicks,boolean whitelisted,boolean banned) {}
    record EffectType(int id,String key,String translation,boolean instant,int color,String category) {}
    record Effect(String key,int duration,int amplifier,boolean ambient,boolean particles,boolean icon) {}
    record EntityInfo(UUID id,String key,int numericId,Position position,UUID shooter,double dx,double dy,double dz) {}
    record Border(double x, double z, double size, double damageBuffer, double damageAmount,
                  int warningTime, int warningDistance, double maxSize, double maxCenter) {}
    record ServerInfo(String motd, String address, int port, int capacity, int view, int simulation,
                      boolean online, boolean hardcore, String gameMode) {}
    record Sender(UUID player, Consumer<String> output, boolean admin) {}
    // Null targets retain native broadcast. Inside a selection, an absent
    // viewer receives nothing and a null rendering retains the shared line.
    record ChatView(String rendered) {}
    record ChatTargets(Map<UUID,ChatView> players,ChatView console) {
        public ChatTargets { players=Map.copyOf(players); }
    }
    record Chat(boolean cancelled, String message,String display,boolean formatted,ChatTargets targets) {
        public Chat(boolean cancelled,String message) { this(cancelled,message,null,false,null); }
        public Chat(boolean cancelled,String message,String display,boolean formatted) {
            this(cancelled,message,display,formatted,null);
        }
    }
    record ObjectiveInfo(boolean readOnly,boolean hearts) {}
    enum TeamEdit { ADD_ENTRY,REMOVE_ENTRY,FRIENDLY_INVISIBLES,COLOR,COLLISION,PREFIX,SUFFIX,UNREGISTER }
    record TeamInfo(String name,String display,String prefix,String suffix,String color,Set<String> entries,
                    long token,boolean seeFriendlyInvisibles,String collision) {
        public TeamInfo { entries=Set.copyOf(entries); }
        public TeamInfo(String name,String display,String prefix,String suffix,String color,Set<String> entries) {
            this(name,display,prefix,suffix,color,entries,0,true,"ALWAYS");
        }
        public static String checkKey(String key) {
            if (key==null || key.isEmpty() || key.length()>32767) throw new IllegalArgumentException("Invalid team name or entry");
            return key;
        }
    }
    record Replaced(Position position,State state) {}
    record Placement(UUID player,List<Replaced> replaced,Position against,StackData stack,boolean offHand) {
        public Placement { replaced=List.copyOf(replaced); }
    }
    record BreakResult(boolean cancelled,int experience,boolean dropItems) {}
    /** The stack is the proposed pickup, not the part remaining on the ground. */
    record Pickup(UUID player,EntityInfo item,StackData stack,int remaining,int delay,UUID owner,UUID thrower) {}
    record PickupResult(boolean cancelled,int delay) {}
    /** Destination stacks after Forge's hand swap callbacks. */
    record HandSwap(StackData main,StackData off) {}
    enum Use { DEFAULT, ALLOW, DENY }
    record UseResult(Use block,Use item) {
        public static final UseResult DENIED=new UseResult(Use.DENY,Use.DENY);
        public boolean cancelled() { return block==Use.DENY && item==Use.DENY; }
        // A Bukkit listener cannot reopen an action already denied by Forge.
        public UseResult merge(Use nextBlock,Use nextItem) {
            return new UseResult(combine(block,nextBlock),combine(item,nextItem));
        }
        private static Use combine(Use initial,Use next) {
            if (initial==Use.DENY || next==Use.DENY) return Use.DENY;
            return initial==Use.ALLOW || next==Use.ALLOW ? Use.ALLOW : Use.DEFAULT;
        }
    }
    /** Relative hit point for right clicks. Left-click packets only carry a face. */
    record Hit(double x,double y,double z) {}
    record Interaction(UUID player,Position pos,String block,boolean nativeBlock,String face,
                       StackData stack,boolean offHand,Hit hit,UseResult original) {}
    /** Vanilla slot order, 0..35 storage, 36..39 armor and 40 offhand. */
    record Abilities(boolean flight,boolean flying,float walkingSpeed,float flyingSpeed) {}
    record State(String serialized,int light,boolean occluding,boolean correctTool,boolean ticking) {}
    /** Native-only stacks occupy a slot but cannot survive a Bukkit item round trip. */
    record StackData(String key,int amount,String tag,boolean nativeOnly) {
        public StackData(String key,int amount,String tag) { this(key,amount,tag,false); }
        public static final StackData EMPTY=new StackData("minecraft:air",0,"");
    }
    enum StorageType {
        HOPPER(5), CHEST(27), BARREL(27), DISPENSER(9), DROPPER(9);
        public final int slots;
        StorageType(int slots) { this.slots=slots; }
        void checkSize(int size) {
            if (size!=slots && (this!=CHEST || size!=54))
                throw new IllegalArgumentException("Invalid "+this+" inventory size");
        }
    }
    record Storage(Position location,StorageType type,List<StackData> items) {
        public Storage {
            Objects.requireNonNull(location);
            Objects.requireNonNull(type);
            items=List.copyOf(items);
            type.checkSize(items.size());
        }
    }
    record HopperMove(Storage source,Storage destination,StackData item,boolean push) {}
    record HopperPickup(Storage inventory,EntityInfo item,StackData stack,int delay,UUID owner,UUID thrower) {}
    record BucketUse(UUID player,Position affected,Position clicked,String face,boolean offHand,
                     StackData bucket,StackData result,boolean fill) {}
    /** Local hit is null for ordinary use. One frame item or main, off, feet, legs, chest and head. */
    record EntityUse(UUID player,EntityInfo target,boolean offHand,Hit hit,List<StackData> items,
                     int rotation,String facing) {
        public EntityUse {
            items=List.copyOf(items);
            if (items.size()!=("minecraft:armor_stand".equals(target.key()) ? 6 : 1) || rotation<0 || rotation>=8)
                throw new IllegalArgumentException("Invalid interaction target");
        }
    }
    record ItemDetails(String name,List<String> lore,Integer model,int damage,boolean unbreakable,int flags) {
        public static final ItemDetails EMPTY=new ItemDetails(null,List.of(),null,0,false,0);
        public ItemDetails { lore=List.copyOf(lore); }
    }
    record PotionDetails(String base,Integer color,List<Effect> effects) {
        public static final PotionDetails EMPTY=new PotionDetails(null,null,List.of());
        public PotionDetails { effects=List.copyOf(effects); }
    }
    interface Host {
        boolean primary();
        Path root();
        ServerInfo info();
        List<UUID> online();
        User user(UUID id);
        default ObjectiveInfo objective(String name) { return new ObjectiveInfo(false,false); }
        default TeamInfo team(String key,boolean byEntry) { return null; }
        default List<TeamInfo> teams() { return List.of(); }
        default TeamInfo registerTeam(String name) { throw new UnsupportedOperationException(); }
        /** Returns the updated snapshot, or null after unregister or a missing removal. */
        default TeamInfo changeTeam(TeamInfo expected,TeamEdit edit,String value) { throw new UnsupportedOperationException(); }
        default boolean playedBefore(UUID id) { return false; }
        default String language(UUID id) { return "en_us"; }
        List<Level> levels();
        default Border border(String world) { throw new UnsupportedOperationException(); }
        default boolean insideBorder(Position location) { throw new UnsupportedOperationException(); }
        /** Keys of a server registry, with their structure type key where relevant. */
        default Map<String,String> registry(String path) { return Map.of(); }
        default Map<String,Set<String>> tags(String registry) { return Map.of(); }
        int tick();
        long[] tickTimes();
        void message(UUID id, String json, boolean overlay);
        void console(String text);
        void kick(UUID id, String json);
        void teleport(UUID id, Position target);
        default void compass(UUID id,Position target) { throw new UnsupportedOperationException(); }
        void gameMode(UUID id, String mode);
        void health(UUID id, double value);
        void food(UUID id, int value);
        default Position bed(UUID id) { return null; }
        default Vitals vitals(UUID id) { throw new UnsupportedOperationException(); }
        default void saturation(UUID id,float value) { throw new UnsupportedOperationException(); }
        default void exhaustion(UUID id,float value) { throw new UnsupportedOperationException(); }
        default void air(UUID id,int ticks) { throw new UnsupportedOperationException(); }
        default void fire(UUID id,int ticks) { throw new UnsupportedOperationException(); }
        default List<EffectType> effectTypes() { return List.of(); }
        default List<Effect> effects(UUID id) { return List.of(); }
        default boolean addEffect(UUID id,Effect effect) { throw new UnsupportedOperationException(); }
        default boolean removeEffect(UUID id,String key) { throw new UnsupportedOperationException(); }
        default void operator(UUID id,boolean value) { throw new UnsupportedOperationException(); }
        default int invulnerableTicks(UUID id) { return 0; }
        default void invulnerableTicks(UUID id,int ticks) { throw new UnsupportedOperationException(); }
        default boolean hasPassengers(UUID id) { return false; }
        default int entityId(UUID id) { throw new UnsupportedOperationException(); }
        default List<EntityInfo> passengers(UUID id) { throw new UnsupportedOperationException(); }
        default boolean passenger(UUID id) { return false; }
        default boolean dismount(UUID id) { return false; }
        default EntityInfo vehicle(UUID id) { return null; }
        default boolean eject(UUID id) { return false; }
        default List<EntityInfo> projectiles(String world) { return List.of(); }
        default float fallDistance(UUID id) { return 0; }
        default void fallDistance(UUID id,float distance) { throw new UnsupportedOperationException(); }
        default java.util.concurrent.CompletableFuture<Boolean> requestChunk(String world,int x,int z,boolean generate) {
            throw new UnsupportedOperationException();
        }
        default java.util.concurrent.CompletableFuture<Boolean> prepareTeleport(Position target) {
            return requestChunk(target.world(),(int)Math.floor(target.x())>>4,(int)Math.floor(target.z())>>4,true);
        }
        default String chunkStatus() { return "asyncChunks unavailable"; }
        default Abilities abilities(UUID id) { return new Abilities(false,false,0.2F,0.1F); }
        default void abilities(UUID id,Abilities next) { throw new UnsupportedOperationException(); }
        default int selected(UUID id) { return 0; }
        default void selected(UUID id,int slot) { throw new UnsupportedOperationException(); }
        /** Exact minecraft paths accepted by this runtime, without legacy aliases. */
        default void materialKeys(Set<String> items,Set<String> blocks) {}
        default StackData item(UUID id,int slot) { return StackData.EMPTY; }
        default void items(UUID id,Map<Integer,StackData> changes) { throw new UnsupportedOperationException(); }
        default void inventorySync(UUID id) { throw new UnsupportedOperationException(); }
        default void syncSelection(UUID id) { throw new UnsupportedOperationException(); }
        default void closeInventory(UUID id) { throw new UnsupportedOperationException(); }
        /** Only valid during a native storage callback. The candidate opener is not yet installed. */
        default List<UUID> chestViewers(ClosedChest chest) { return List.of(chest.player()); }
        default boolean chestCurrent(ClosedChest chest) { return true; }
        default void closeChest(ClosedChest chest) { closeInventory(chest.player()); }
        default List<UUID> storageViewers(Storage storage) { return List.of(); }
        default boolean sleeping(UUID id) { return false; }
        default boolean sleepingIgnored(UUID id) { return false; }
        default void sleepingIgnored(UUID id,boolean ignored) { throw new UnsupportedOperationException(); }
        default boolean openMenu(UUID player,long token,long inventory,String titleJson,List<StackData> contents) {
            return false;
        }
        default boolean menuActive(UUID player,long token) { return false; }
        default boolean menuClosing(UUID player,long token) { return false; }
        // A synchronous mod callback can inspect an in-flight vanilla debit.
        // Publish just that inventory, without broadcasting or running listeners.
        default void refreshMenu(long inventory) {}
        /** Publish synchronously once after native writes, before any container listener can reenter. */
        default void menuItems(UUID player,long token,Map<Integer,StackData> changes,Runnable publish) {
            menuItems(player,token,null,changes,publish);
        }
        /** Compare the native targets with the immutable opening or active snapshot before committing. */
        default void menuItems(UUID player,long token,List<StackData> expected,Map<Integer,StackData> changes,Runnable publish) {
            throw new UnsupportedOperationException();
        }
        default void closeMenu(UUID player,long token) { throw new UnsupportedOperationException(); }
        default StackData menuCursor(UUID player,long token) { throw new UnsupportedOperationException(); }
        default void menuCursor(UUID player,long token,StackData value) { throw new UnsupportedOperationException(); }
        default ItemDetails details(String tag) { return ItemDetails.EMPTY; }
        default String applyDetails(String tag,ItemDetails meta) { throw new UnsupportedOperationException(); }
        default Map<String,Integer> enchantments(String tag) { throw new UnsupportedOperationException(); }
        default String applyEnchantments(String tag,Map<String,Integer> levels) { throw new UnsupportedOperationException(); }
        default boolean serializableItem(String tag) { return tag.isEmpty(); }
        default PotionDetails potionDetails(String tag) { return PotionDetails.EMPTY; }
        default String applyPotionDetails(String tag,PotionDetails meta) { throw new UnsupportedOperationException(); }
        void experience(UUID id, int value, boolean levels);
        default void experienceProgress(UUID id,float value) { throw new UnsupportedOperationException(); }
        default void experienceLevel(UUID id,int value) { throw new UnsupportedOperationException(); }
        default void totalExperience(UUID id,int value) { throw new UnsupportedOperationException(); }
        void time(String world, long ticks);
        String block(Position pos);
        default boolean air(Position pos) {
            return switch(block(pos)) {
                case "minecraft:air","minecraft:cave_air","minecraft:void_air" -> true;
                default -> false;
            };
        }
        default boolean liquid(Position pos) {
            var key=block(pos);
            return key.equals("minecraft:water") || key.equals("minecraft:lava");
        }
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
        default boolean pluginRoot(String name) { return false; }
        void commands(Set<String> labels);
        default void updateCommands(UUID player) {}
        default void queueCommands(UUID player) {}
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
    /** Called on the server owner after a datapack reload has bound the new tags. */
    default void tagsUpdated() {}
    default boolean loginProtection() { return false; }
    default boolean locked(UUID id) { return false; }
    default boolean primaryChat() { return false; }
    default boolean movementListener() { return false; }
    /** Null leaves vanilla movement untouched. A position requests an owner-side correction. */
    default Position moving(UUID id,Position from,Position to) { return null; }
    /** The packet may be superseded even by a teleport to the exact same pose. */
    default Position moving(UUID id,Position from,Position to,java.util.function.BooleanSupplier current) {
        return moving(id,from,to);
    }
    /** Immutable native storage snapshot. The original close-only constructor remains available. */
    record ClosedChest(UUID player,int containerId,String title,Position location,List<StackData> items,
                       StorageType type,StackData cursor) {
        public ClosedChest(UUID player,int containerId,String title,Position location,List<StackData> items) {
            this(player,containerId,title,location,items,StorageType.CHEST,StackData.EMPTY);
        }
        public ClosedChest(UUID player,int containerId,String title,Position location,List<StackData> items,
                           boolean barrel,StackData cursor) {
            this(player,containerId,title,location,items,barrel ? StorageType.BARREL : StorageType.CHEST,cursor);
        }
        public boolean barrel() { return type==StorageType.BARREL; }
        public ClosedChest {
            Objects.requireNonNull(player);
            Objects.requireNonNull(title);
            Objects.requireNonNull(type);
            Objects.requireNonNull(cursor);
            items=List.copyOf(items);
            type.checkSize(items.size());
        }
    }
    void tick(boolean start);
    default boolean channelsIdle() { return false; }
    /** Read-only owner snapshot. It never reserves a shutdown. */
    default String shutdownBlocker() { return "unavailable"; }
    default boolean tryQuiesce() { return false; }
    default void resumeChannels() {}
    default boolean interestedInChestClose() { return false; }
    default void chestClosed(ClosedChest chest) {}
    default boolean interestedInChestOpen() { return false; }
    default boolean interestedInChestClick() { return false; }
    default boolean interestedInChestDrag() { return false; }
    /** True allows the original native operation. The bridge never commits a simulated transfer. */
    default boolean chestOpening(ClosedChest chest) { return true; }
    default boolean chestClick(ClosedChest chest,MenuClick click) { return true; }
    default boolean chestDrag(ClosedChest chest,MenuDrag drag) { return true; }
    /** Tokens name a single opening. Contents and click inputs come from the server, never the client prediction. */
    record MenuClick(UUID player,long token,int slot,int button,String action,
                     StackData cursor,StackData current,StackData swap,boolean creative) {}
    record MenuDrag(UUID player,long token,boolean right,StackData before,StackData after,
                    Map<Integer,StackData> changes) {
        public MenuDrag { changes=Map.copyOf(changes); }
    }
    default boolean menuClick(MenuClick click) { return false; }
    default boolean menuDrag(MenuDrag drag) { return false; }
    // Closing a previous native container can edit the still detached opening.
    default List<StackData> menuInitial(UUID player,long token,List<StackData> beforeClose) { return beforeClose; }
    default void menuChanged(UUID player,long token,List<StackData> contents) {}
    default void menuClosed(UUID player,long token,List<StackData> finalSlots) {}
    boolean command(Sender source, String label, String[] args);
    boolean allowed(UUID id, boolean admin, String label);
    boolean interestedInCommandSend();
    boolean commandSession(UUID id);
    boolean filteringCommands(UUID id);
    Set<String> visibleCommands(UUID id,Set<String> labels);
    List<String> complete(Sender source, String label, String[] args);
    Set<String> labels();
    List<String> status();
    String preLogin(UUID id,String name,java.net.InetAddress address);
    String login(UUID id,java.net.InetAddress address);
    void joined(UUID id);
    void quit(UUID id);
    void changedWorld(UUID id, String from);
    void respawn(UUID id);
    default boolean interestedInInteract(UUID id) { return false; }
    default boolean interestedInChanges(UUID id) { return false; }
    default boolean denyChange(dev.soil.api.Soil.BlockChange change) { return false; }
    default UseResult interact(Interaction click) { return click.original(); }
    boolean interestedInPlace();
    boolean place(Placement change);
    boolean interestedInBreak();
    BreakResult breaking(UUID id,Position pos,int experience);
    /** Only a decision. The host rechecks both endpoints before the native operation. */
    default boolean interestedInHopperMove() { return false; }
    default boolean interestedInHopperPickup() { return false; }
    default boolean hopperMove(HopperMove move) { return true; }
    default boolean hopperPickup(HopperPickup pickup) { return true; }
    default boolean interestedInBucket(UUID id,boolean fill) { return false; }
    default boolean bucket(BucketUse input) { return true; }
    default boolean interestedInEntityUse(UUID player,boolean precise) { return false; }
    default boolean entityUse(EntityUse input) { return true; }
    default boolean interestedInStandManipulation(UUID player) { return false; }
    /** Slot indexes the six entries in the armor stand's EntityUse snapshot. */
    default boolean manipulateStand(EntityUse input,int slot,StackData held) { return true; }
    default boolean interestedInFrameChange(UUID player) { return false; }
    /** The proposed stack is the interaction hand on placement, or the displayed item on rotation. */
    default boolean changeFrame(EntityUse input,StackData proposed,boolean place) { return true; }
    boolean interestedInPickup();
    default PickupResult pickup(Pickup item) { return pickup(item,()->true); }
    PickupResult pickup(Pickup item,java.util.function.BooleanSupplier current);
    boolean interestedInDrop(UUID id);
    boolean interestedInSwap(UUID id);
    boolean interestedInHeld(UUID id);
    boolean denyHeld(UUID player,int previous,int next);
    boolean denyDrop(UUID player,StackData offered);
    /** Null aborts the pending swap. */
    HandSwap swapHands(UUID player,HandSwap proposal);
    boolean gameMode(UUID player,String mode);
    Chat commandLine(UUID id, String message);
    /** Null message keeps the unmodified native component, signatures and filtering intact. */
    Chat chat(UUID id,String raw,String decorated);
    Set<String> declaredPermissions();
    boolean pluginPermission(UUID player,String node);
    Decision explicitPermission(UUID player,String node);
    void close();
}

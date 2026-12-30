package dev.soil.runtime;

import dev.soil.contract.Bridge;
import dev.soil.contract.Bridge.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import org.bukkit.*;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryView;

class BridgeTest implements Host {
    final Thread owner = Thread.currentThread();
    final Path base;
    final UUID user = UUID.fromString("caacdf5e-3424-42b8-8fa6-e987eb1b20bc");
    final UUID level = UUID.fromString("6681dc36-cbf0-4331-8e27-41f72687a911");
    final List<String> messages = new CopyOnWriteArrayList<>();
    Set<String> labels = Set.of();
    int age, checks;
    BridgeTest(Path base) { this.base=base; }
    public boolean primary() { return Thread.currentThread()==owner; }
    public Path root() { return base; }
    public ServerInfo info() { return new ServerInfo("Test", "", 25565, 40, 6, 3, true, false,"survival"); }
    public List<UUID> online() { return List.of(user); }
    public User user(UUID id) {
        if (!id.equals(user)) return null;
        return new User(id,"SoilTester",false,new Position("minecraft:overworld",0,70,0,0,0),19,0,20,20,"survival","127.0.0.1");
    }
    private final List<CompletableFuture<Boolean>> delayed=new ArrayList<>();
    public TeamInfo team(String name,boolean entry) {
        if (!primary()) throw new AssertionError("off-thread scoreboard");
        if (!name.equals(entry?"SoilTester":"SoilTeam")) return null;
        return new TeamInfo("SoilTeam","\"Team\"","\"[Soil]\"","\"!\"","gold",Set.of("SoilTester"));
    }
    public CompletableFuture<Boolean> requestChunk(String world,int x,int z,boolean generate) {
        if (x==32) {
            var future=new CompletableFuture<Boolean>();
            delayed.add(future);
            return future;
        }
        require(primary(),"chunk request on owner");
        return CompletableFuture.completedFuture(generate || x==0);
    }
    public boolean playedBefore(UUID id) {
        if (!primary()) throw new AssertionError("off-thread player data");
        return user.equals(id);
    }
    public Border border(String world) { return new Border(3.5,8,20,5,0.2,15,5,59999968,29999984); }
    public boolean insideBorder(Position p) { return Math.abs(p.x()-3.5)<10 && Math.abs(p.z()-8)<10; }
    public List<Level> levels() {
        return List.of(new Level("minecraft:overworld","world",level,10,10,1,-64,320,user(user).position(),"normal"));
    }
    public Map<String,String> registry(String path) {
        var result=new HashMap<String,String>();
        if (path.equals("instrument") || path.equals("game_event")) {
            var type=path.equals("instrument") ? MusicInstrument.class : GameEvent.class;
            for (var field:type.getFields()) if (field.getType()==type)
                result.put("minecraft:"+field.getName().toLowerCase(Locale.ROOT)+(type==MusicInstrument.class ? "_goat_horn" : ""),"");
        }
        return result;
    }
    private Map<String,Set<String>> blockTags=Map.of("soiltest:crop",Set.of("minecraft:stone","soiltest:stone"));
    private int blockTagReads;
    @Override public Map<String,Set<String>> tags(String registry) {
        if (!primary()) throw new AssertionError("tag registry read off owner");
        if (registry.equals("blocks")) { blockTagReads++;return blockTags; }
        if (registry.equals("items")) return Map.of("soiltest:crop",Set.of("minecraft:apple"));
        return Map.of();
    }
    private void tagReload(Bridge bridge) throws Exception {
        var key=Objects.requireNonNull(NamespacedKey.fromString("soiltest:crop"));
        var held=Bukkit.getTag("blocks",key,Material.class);
        var item=Bukkit.getTag("items",key,Material.class);
        require(held!=null && held.isTagged(Material.STONE) && !held.isTagged(Material.DIRT) &&
                held.getValues().equals(Set.of(Material.STONE)),"native tag members with Bukkit equivalents");
        var original=held.getValues();
        int before=blockTagReads;
        blockTags=Map.of("soiltest:crop",Set.of("minecraft:dirt"),"soiltest:new",Set.of("minecraft:sand"),
                "soiltest:empty",Set.of());
        require(held.isTagged(Material.STONE) && blockTagReads==before,"published tags unchanged before rebind");
        require(CompletableFuture.supplyAsync(()->{
            try { bridge.tagsUpdated();return false; }
            catch (IllegalStateException expected) { return true; }
        }).get(5,TimeUnit.SECONDS) && blockTagReads==before,"only the owner can publish a reload");
        bridge.tagsUpdated();
        require(blockTagReads==before+1 && !held.isTagged(Material.STONE) && held.isTagged(Material.DIRT) &&
                held.getValues().equals(Set.of(Material.DIRT)) && original.equals(Set.of(Material.STONE)),
                "previously held tag tracks the new binding while old sets stay snapshots");
        require(item!=null && item.getValues().equals(Set.of(Material.APPLE)) &&
                Bukkit.getTag("blocks",key,Material.class).isTagged(Material.DIRT),"registry-specific tag refresh");
        var seen=new HashSet<String>();
        Bukkit.getTags("blocks",Material.class).forEach(t->seen.add(t.getKey().toString()));
        require(seen.equals(Set.of("soiltest:crop","soiltest:new","soiltest:empty")) &&
                Bukkit.getTag("blocks",NamespacedKey.fromString("soiltest:empty"),Material.class).getValues().isEmpty(),
                "new and explicitly empty tags are enumerable");
        require(CompletableFuture.supplyAsync(()->held.isTagged(Material.DIRT) &&
                held.getValues().equals(Set.of(Material.DIRT))).get(5,TimeUnit.SECONDS) && blockTagReads==before+1,
                "cached tag reads use immutable data without another registry visit");
        blockTags=Map.of();
        bridge.tagsUpdated();
        require(!held.isTagged(Material.DIRT) && held.getValues().isEmpty() &&
                Bukkit.getTag("blocks",key,Material.class)==null &&
                !Bukkit.getTags("blocks",Material.class).iterator().hasNext(),"removed tags are empty and unlisted");
        blockTags=Map.of("soiltest:crop",Set.of("minecraft:stone"));
        bridge.tagsUpdated();
        require(held.isTagged(Material.STONE) && !held.isTagged(Material.DIRT),"a held tag can be rebound after removal");
    }
    public int tick() { return age; }
    public long[] tickTimes() { return new long[]{25_000_000L,45_000_000L}; }
    public void message(UUID id,String json,boolean overlay) { require(user.equals(id)&&primary(),"sender"); messages.add(json); }
    public void console(String line) { messages.add(line); }
    public void kick(UUID id,String json) { throw new AssertionError("kick"); }
    private int closedMenus;
    private int commandRefreshes;
    public void updateCommands(UUID id) {
        if (!primary() || !user.equals(id)) throw new AssertionError("command refresh owner");
        commandRefreshes++;
    }
    public void closeInventory(UUID id) {
        if (!primary() || !user.equals(id)) throw new AssertionError("menu owner");
        closedMenus++;
    }
    private final Map<Integer,StackData> inventory=new HashMap<>();
    private final Set<Integer> writtenSlots=new TreeSet<>();
    private Set<String> itemKeys=Set.of(),blockKeys=Set.of();
    @Override public void materialKeys(Set<String> items,Set<String> blocks) {
        itemKeys=items;
        blockKeys=blocks;
    }
    @Override public StackData item(UUID id,int slot) {
        if (!primary() || !user.equals(id)) throw new AssertionError("inventory owner");
        return inventory.getOrDefault(Objects.checkIndex(slot,41),StackData.EMPTY);
    }
    @Override public void items(UUID id,Map<Integer,StackData> changes) {
        if (!primary() || !user.equals(id)) throw new AssertionError("inventory write owner");
        writtenSlots.addAll(changes.keySet());
        changes.forEach((i,d)->{ if (d.amount()==0) inventory.remove(i);else inventory.put(i,d); });
    }
    private void rejectsInventoryWrite(Runnable change) {
        var before=Map.copyOf(inventory);
        writtenSlots.clear();
        try { change.run();throw new AssertionError("Replaced an unrepresentable stack"); }
        catch (UnsupportedOperationException expected) {
            require(inventory.equals(before) && writtenSlots.isEmpty(),"inventory transaction rejected before writing");
        }
    }
    private void mixedInventory(Player player) {
        var inv=player.getInventory();
        var custom=new StackData("soiltest:copper_gear",7,"{soil:42}");
        var unknown=new StackData("minecraft:missing_material",2,"");
        var alias=new StackData("minecraft:di.amond",3,"");
        inventory.put(0,custom);
        inventory.put(1,new StackData("minecraft:diamond",63,""));
        inventory.put(3,unknown);
        inventory.put(4,alias);
        inventory.put(40,custom);
        require(inv.firstEmpty()==2 && !inv.isEmpty() && itemKeys.contains("diamond") &&
                !itemKeys.contains("missing_material") && !itemKeys.contains("di.amond") && !itemKeys.contains("air") &&
                blockKeys.containsAll(Set.of("air","glass","chest","barrel")) && !blockKeys.contains("diamond"),
                "unmapped stacks occupy slots and the host receives only exact item and block paths");
        require(inv.contains(Material.DIAMOND,63) && !inv.contains(Material.DIAMOND,64) &&
                inv.first(Material.DIAMOND)==1 && inv.all(Material.DIAMOND).keySet().equals(Set.of(1)),
                "material queries skip foreign, missing and approximate keys");
        var request=new org.bukkit.inventory.ItemStack(Material.DIAMOND,3);
        writtenSlots.clear();
        require(inv.addItem(request).isEmpty() && writtenSlots.equals(Set.of(1,2)) &&
                inv.getItem(1).getAmount()==64 && inv.getItem(2).getAmount()==2 &&
                inv.containsAtLeast(request,66),"merge and split a vanilla stack around foreign slots");
        require(inv.contains(new org.bukkit.inventory.ItemStack(Material.DIAMOND,2)) &&
                !inv.contains(request) && inv.first(request)==-1,"exact and aggregate counts stay distinct");
        var take=new org.bukkit.inventory.ItemStack(Material.DIAMOND,65);
        require(inv.removeItem(take).isEmpty() && inv.firstEmpty()==1 && inv.getItem(2).getAmount()==1,
                "remove across vanilla slots");
        inv.remove(Material.DIAMOND);
        require(!inv.contains(Material.DIAMOND) && inventory.equals(Map.of(0,custom,3,unknown,4,alias,40,custom)),
                "material removal keeps all unrepresentable stacks");
        rejectsInventoryWrite(()->inv.setItem(0,request));
        rejectsInventoryWrite(()->inv.clear(3));
        rejectsInventoryWrite(inv::clear);
        rejectsInventoryWrite(()->inv.setStorageContents(new org.bukkit.inventory.ItemStack[]{request}));
        rejectsInventoryWrite(()->inv.setItemInOffHand(null));
        rejectsInventoryWrite(()->inv.getItem(0));
        rejectsInventoryWrite(inv::getContents);
        inventory.clear();
        var special=new StackData("minecraft:diamond",6,"",true);
        inventory.put(2,special);
        writtenSlots.clear();
        require(!inv.contains(Material.DIAMOND) && inv.addItem(request).isEmpty() &&
                inventory.get(2)==special && writtenSlots.equals(Set.of(0)),"Forge capabilities do not merge into vanilla stacks");
        rejectsInventoryWrite(()->inv.setStorageContents(new org.bukkit.inventory.ItemStack[]{request}));
        rejectsInventoryWrite(()->inv.clear(2));
        require(inv.removeItem(take).get(0).getAmount()==62 && inventory.equals(Map.of(2,special)),
                "removal excludes vanilla items with external capabilities");
        inventory.clear();
        for (int i=0;i<36;i++) inventory.put(i,custom);
        writtenSlots.clear();
        var left=inv.addItem(request);
        require(left.size()==1 && left.get(0).getAmount()==3 && inv.firstEmpty()==-1 &&
                writtenSlots.isEmpty(),"full modded storage returns the unsatisfied request");
        inventory.put(40,new StackData("minecraft:diamond",2,""));
        require(inv.removeItem(request).get(0).getAmount()==3 && writtenSlots.isEmpty(),"ordinary removal excludes offhand");
        require(inv.removeItemAnySlot(request).get(0).getAmount()==1 && writtenSlots.equals(Set.of(40)) &&
                !inventory.containsKey(40) && inventory.size()==36,"any-slot removal reaches vanilla offhand only");
        inventory.clear();
        writtenSlots.clear();
    }
    private static boolean rejectsSession(Runnable action) {
        try { action.run();return false; }
        catch (IllegalStateException expected) { return true; }
    }
    private void chestCloses(Bridge bridge,Player player) throws Exception {
        var manager=Bukkit.getPluginManager();
        var probe=new org.bukkit.event.Listener() {
            ClosedChest expected;
            InventoryView view;
            Inventory top,bottom;
            int calls;
            Throwable failure;
            @org.bukkit.event.EventHandler public void close(InventoryCloseEvent event) {
                calls++;
                var chest=expected;
                expected=null; // Count duplicate callbacks without recursively emitting more.
                if (chest==null) return;
                try {
                    view=event.getView();
                    top=event.getInventory();
                    bottom=view.getBottomInventory();
                    require(player.getOpenInventory()==view,"current view during native close");
                    int previous=closedMenus;
                    view.close();
                    player.closeInventory();
                    require(closedMenus==previous,"recursive close never re-enters the native menu");
                    int size=chest.items().size();
                    require(primary() && !event.isAsynchronous() && event.getPlayer()==player &&
                            view.getPlayer()==player && bottom==player.getInventory(),"close runs on the owning session");
                    require(top==view.getTopInventory() && top.getType()==InventoryType.CHEST && top.getSize()==size &&
                            view.getTitle().equals(chest.title()) &&
                            new Location(player.getWorld(),-4,71,8).equals(top.getLocation()),"native chest size, title and location");
                    var copy=view.getItem(size-1);
                    require(copy.getType()==Material.DIAMOND && copy.getAmount()==7,"last chest slot");
                    copy.setAmount(1);
                    if (size==27) top.getContents()[size-1].setAmount(2);
                    else rejectsInventoryWrite(()->top.getItem(0));
                    require(top.getItem(size-1).getAmount()==7 && !top.isEmpty() && top.firstEmpty()==(size==27 ? 0 : 1),
                            "detached item copies and native slot occupancy");
                    rejectsInventoryWrite(()->top.setItem(size-1,null));
                    rejectsInventoryWrite(top::clear);
                    rejectsInventoryWrite(()->view.setItem(0,copy));
                    require(view.getItem(size).getType()==Material.STONE && view.convertSlot(size+26)==35 &&
                            view.getItem(size+27).getType()==Material.APPLE && view.convertSlot(size+35)==8,
                            "chest window maps storage before the hotbar");
                    require(view.countSlots()==size+41 &&
                            java.util.stream.IntStream.range(size+36,view.countSlots()).allMatch(i->view.getItem(i)==null),
                            "Paper's remaining five slots never alias player storage");
                    try { view.getItem(view.countSlots());throw new AssertionError("slot outside the view"); }
                    catch (IllegalArgumentException expectedBoundary) { /* first invalid slot */ }
                    bridge.chestClosed(chest);
                } catch (Throwable t) { failure=t; } // Dispatch isolates listener failures.
            }
        };
        manager.registerEvents(probe,manager.getPlugin("SoilWelcome"));
        try {
            inventory.put(9,new StackData("minecraft:stone",3,""));
            inventory.put(0,new StackData("minecraft:apple",2,""));
            var pos=new Position("minecraft:overworld",-4,71,8,0,0);
            for (int size:List.of(27,54)) {
                var slots=new ArrayList<>(Collections.nCopies(size,StackData.EMPTY));
                slots.set(size-1,new StackData("minecraft:diamond",7,""));
                if (size==54) slots.set(0,new StackData("soiltest:gear",1,""));
                var chest=new ClosedChest(user,size,"Storage "+size,pos,slots);
                int before=probe.calls;
                probe.expected=chest;
                bridge.chestClosed(chest);
                if (probe.failure!=null) throw new AssertionError("chest close callback",probe.failure);
                require(probe.calls==before+1 && probe.expected==null,"one callback despite recursive close");
                require(rejectsSession(probe.view::getBottomInventory) && rejectsSession(()->probe.top.getItem(0)),
                        "view and captured top retire when the callback returns");
            }
            var last=new ClosedChest(user,7,"Offline",pos,Collections.nCopies(27,StackData.EMPTY));
            require(CompletableFuture.supplyAsync(()->rejectsSession(()->bridge.chestClosed(last))).get(3,TimeUnit.SECONDS)
                    && probe.calls==2,"worker cannot dispatch a chest close");
            bridge.quit(user);
            bridge.chestClosed(last);
            require(probe.calls==2,"close cannot recreate a retired session");
            var next=Bukkit.getPlayer(user);
            int before=closedMenus;
            require(next!=null && next!=player && rejectsSession(probe.view::close) &&
                    rejectsSession(()->probe.bottom.clear(0)) && closedMenus==before &&
                    next.getInventory().getItem(0).getAmount()==2,"stale view cannot close or edit a new login");
        } finally {
            org.bukkit.event.HandlerList.unregisterAll(probe);
            inventory.clear();
            writtenSlots.clear();
        }
    }
    private final List<Position> teleports=new ArrayList<>();
    public void teleport(UUID id,Position target) {
        require(primary() && user.equals(id),"teleport belongs to owner and player");
        teleports.add(target);
    }
    public void gameMode(UUID id,String mode) { throw new AssertionError("game mode"); }
    public void health(UUID id,double n) { throw new AssertionError("health"); }
    public void food(UUID id,int n) { throw new AssertionError("food"); }
    public void experience(UUID id,int n,boolean levels) { throw new AssertionError("xp"); }
    public void time(String world,long ticks) { throw new AssertionError("time"); }
    private String blockKey="minecraft:stone";
    private boolean testingBlocks,refuseBlockWrite,lastPhysics;
    public String block(Position p) {
        int split=blockKey.indexOf('[');
        return split<0 ? blockKey : blockKey.substring(0,split);
    }
    public State blockState(Position p) { return state(blockKey); }
    public boolean setBlock(Position p,String name,boolean physics) {
        if (!primary() || !testingBlocks) throw new AssertionError("unexpected mutation");
        if (refuseBlockWrite) return false;
        if (blockKey.equals(name)) return true;
        if (blockKey.startsWith("soiltest:")) throw new UnsupportedOperationException("Native test block");
        blockKey=name;
        lastPhysics=physics;
        return true;
    }
    private void moddedBlock(World world) {
        testingBlocks=true;
        blockKey="soiltest:brick";
        try {
            var block=world.getBlockAt(2,80,2);
            require(!block.isEmpty() && !block.isLiquid(),"native solids can be queried without a Bukkit material");
            var state=block.getState();
            block.setBlockData(state.getBlockData(),false);
            require(blockKey.equals("soiltest:brick"),"same native block state is a no-op");
            var glass=Bukkit.createBlockData("minecraft:glass");
            for (Runnable change:List.<Runnable>of(()->block.setType(Material.AIR,false),()->block.setBlockData(glass))) {
                try { change.run();throw new AssertionError("Overwrote native block"); }
                catch (UnsupportedOperationException expected) {
                    require(blockKey.equals("soiltest:brick"),"native write refusal reaches the plugin");
                }
            }
            blockKey="minecraft:water";
            require(block.isLiquid() && !block.isEmpty() && block.getType()==Material.WATER &&
                    state.getBlockData().getAsString().equals("soiltest:brick"),"native state retains its original key");
            try { state.getType();throw new AssertionError("Modded block relabelled as a Bukkit material"); }
            catch (UnsupportedOperationException expected) { require(true,"unmapped state type rejected"); }
            blockKey="minecraft:cave_air";
            require(block.isEmpty() && !block.isLiquid(),"non-standard air remains empty");
            block.setType(Material.GLASS);
            require(lastPhysics && block.getType()==Material.GLASS,"plain block writes use physics by default");
            var stairs=Bukkit.createBlockData("minecraft:oak_stairs[facing=west,half=top]");
            block.setBlockData(stairs,false);
            require(!lastPhysics && block.getBlockData().equals(stairs),"explicit state and physics survive the write");
            refuseBlockWrite=true;
            try { block.setType(Material.OAK_STAIRS,false);throw new AssertionError("Ignored refused state reset"); }
            catch (IllegalStateException expected) {
                require(block.getBlockData().equals(stairs),"same material cannot mask a failed property reset");
            }
        } finally { blockKey="minecraft:stone";testingBlocks=false;refuseBlockWrite=false; }
    }
    public boolean loaded(Position p) { return true; }
    public boolean dispatch(UUID id,String line) { throw new AssertionError("unexpected dispatch "+line); }
    public void commands(Set<String> names) { labels=Set.copyOf(names); }
    void require(boolean value,String why) {
        if (!value) throw new AssertionError(why+" messages="+messages);
        checks++;
    }
    boolean has(String value) { return messages.stream().anyMatch(s->s.contains(value)); }
    private Chat chat(Bridge bridge,String body) throws Exception {
        var raw="{\"text\":\""+body+"\"}";
        return CompletableFuture.supplyAsync(()->bridge.chat(user,body,raw)).get(5,TimeUnit.SECONDS);
    }
    @SuppressWarnings("deprecation")
    private void chatBoundaries(Bridge bridge,Player player) throws Exception {
        var manager=Bukkit.getPluginManager();
        var plugin=manager.getPlugin("SoilWelcome");
        var listener=new org.bukkit.event.Listener(){};
        var priority=org.bukkit.event.EventPriority.HIGH;
        var tooLong="x".repeat(65536);
        var invalidForwarded=new java.util.concurrent.atomic.AtomicBoolean();
        var formatGuarded=new java.util.concurrent.atomic.AtomicBoolean();
        manager.registerEvent(org.bukkit.event.player.AsyncPlayerChatEvent.class,listener,priority,(registered,event)->{
            var e=(org.bukkit.event.player.AsyncPlayerChatEvent)event;
            var set=e.getRecipients();
            switch (e.getMessage()) {
                case "solo-predicate" -> set.removeIf(p->p!=e.getPlayer());
                case "solo-retain" -> set.retainAll(Set.of(e.getPlayer()));
                case "solo-replace" -> { set.clear();set.add(e.getPlayer()); }
                case "solo-iterator" -> { var it=set.iterator();it.next();it.remove();set.add(e.getPlayer()); }
                case "read-only" -> set.forEach(Player::getName);
                case "legacy-null" -> e.setMessage(null);
                case "format-null" -> {
                    String before=e.getFormat();
                    try { e.setFormat(null); }
                    catch (NullPointerException expected) { formatGuarded.set(before.equals(e.getFormat())); }
                }
                case "legacy-huge-format" -> { e.setFormat("[%1$s] %2$s");e.setMessage(tooLong); }
                case "legacy-huge" -> e.setMessage(tooLong);
                case "name-huge" -> { e.getPlayer().setDisplayName(tooLong);e.setFormat("<%s> %s"); }
                case "legacy-normal" -> e.setFormat("[%1$s] %2$s");
            }
        },plugin);
        manager.registerEvent(io.papermc.paper.event.player.AsyncChatEvent.class,listener,priority,(registered,event)->{
            var e=(io.papermc.paper.event.player.AsyncChatEvent)event;
            switch (e.signedMessage().message()) {
                case "read-only" -> e.viewers().toArray();
                case "legacy-null","legacy-huge","legacy-huge-format" -> invalidForwarded.set(true);
                case "paper-snapshot" -> e.viewers().removeIf(v->false);
                case "renderer-assertion" -> e.renderer((sender,name,text,viewer)->{
                    throw new AssertionError("fixture rejected render");
                });
                case "paper-huge" -> e.message(net.kyori.adventure.text.Component.text(tooLong));
                case "paper-private-huge" -> {
                    e.viewers().removeIf(v->v!=e.getPlayer());
                    e.message(net.kyori.adventure.text.Component.text(tooLong));
                }
            }
        },plugin);
        try {
            for (String text:List.of("solo-predicate","solo-retain","solo-replace","solo-iterator")) {
                var answer=chat(bridge,text);
                var targets=answer.targets();
                require(!answer.cancelled() && targets!=null && targets.console()==null &&
                        targets.players().keySet().equals(Set.of(user)),"single-player Bukkit selection "+text);
            }
            var all=chat(bridge,"paper-snapshot").targets();
            require(all!=null && all.players().keySet().equals(Set.of(user)) && all.console()!=null,
                    "Paper filter retains the original console and player snapshot");
            var read=chat(bridge,"read-only");
            require(!read.cancelled() && read.targets()==null,"reading both recipient sets keeps native broadcast");
            var normal=chat(bridge,"legacy-normal");
            require(!normal.cancelled() && normal.targets()==null && normal.formatted() &&
                    normal.message().contains("[SoilTester] legacy-normal"),"ordinary Bukkit format");
            var noFormat=chat(bridge,"format-null");
            require(formatGuarded.get() && !noFormat.cancelled() && noFormat.targets()==null && !noFormat.formatted(),
                    "Bukkit rejects a null format without replacing the current format");
            var exact="x".repeat(16384);
            require(exact.equals(ChatEvents.format("%2$s","",exact)),"format accepts the exact output limit");
            require(ChatEvents.format("%2$s!","",exact)==null && ChatEvents.format("%2$s%%","",exact)==null,
                    "trailing literals must respect the output limit");
            require(ChatEvents.format("%1$s%2$s","x",exact)==null && ChatEvents.format("%2$s","",tooLong)==null,
                    "check the remaining space before appending a replacement");
            for (String text:List.of("legacy-null","renderer-assertion","legacy-huge","legacy-huge-format",
                    "paper-huge","paper-private-huge","name-huge"))
                require(chat(bridge,text).cancelled(),"invalid shared or rendered chat "+text);
            require(!invalidForwarded.get(),"invalid legacy text never reaches the Paper event");
        } finally {
            org.bukkit.event.HandlerList.unregisterAll(listener);
            player.setDisplayName(null);
        }
        var next=chat(bridge,"soil-chat-keep");
        require(!next.cancelled() && next.targets()==null,"valid native chat after rejected replacements");
    }
    void cycle(Bridge bridge) throws Exception {
        age++;
        bridge.tick(true);
        bridge.tick(false);
    }
    void run() throws Exception {
        var watcher = new Handler() {
            public void publish(LogRecord record) { if (record.getMessage().contains("WITNESS")) messages.add(record.getMessage()); }
            public void flush() {}
            public void close() {}
        };
        Logger.getLogger("").addHandler(watcher);
        var bridge = (Bridge)Class.forName("dev.soil.runtime.PluginRuntime").getConstructor().newInstance();
        try {
            bridge.start(this);
            bridge.ready();
            require(has("WITNESS load") && has("WITNESS enable 1"),"startup");
            require(has("WITNESS rolled back") && !labels.contains("soilbroken"),"enable rollback");
            require(labels.containsAll(Set.of("soilhello","shellotest","soilspigot","soiladmincheck")),"labels "+labels);
            tagReload(bridge);
            var player=Bukkit.getPlayer(user);
            require(player!=null && player==Bukkit.getPlayerExact("SoilTester"),"canonical player");
            require(!Bukkit.spigot().getConfig().getBoolean("settings.bungeecord",true),"direct Spigot connection");
            var world=player.getWorld();
            moddedBlock(world);
            var board=player.getScoreboard();
            require(board==Bukkit.getScoreboardManager().getMainScoreboard() && board.getTeam("missing")==null,"native scoreboard");
            var team=board.getPlayerTeam(player);
            require(team.getName().equals("SoilTeam") && team.hasEntry(player.getName()) &&
                    team.getColor()==ChatColor.GOLD && team.getPrefix().equals("[Soil]") &&
                    team.getSuffix().equals("!") && team.getSize()==1,"team formatting");
            require(bridge.declaredPermissions().contains("test.declared") && !bridge.declaredPermissions().contains("absent.node"),
                    "only loaded plugin nodes are exported");
            require(!player.hasPermission("test.declared"),"declarations do not grant permissions");
            var border=world.getWorldBorder();
            require(world.getChunkAtAsync(0,0).join().getX()==0 && world.getChunkAtAsync(4,4,false).join()==null,"chunk results");
            require(world.getChunkAtAsync(Integer.MAX_VALUE,0).isCompletedExceptionally(),"reject illegal chunk");
            require(border.getCenter().getWorld()==world && border.getSize()==20 && border.getCenter().getX()==3.5,"world border");
            require(border.isInside(border.getCenter()) && !border.isInside(border.getCenter().add(20,0,0)),"inside border");
            require(CompletableFuture.supplyAsync(player::hasPlayedBefore).get(2,TimeUnit.SECONDS),"login history snapshot");
            var sender=new Sender(user, messages::add,false);
            var console=new Sender(null,messages::add,true);
            bridge.joined(user);
            mixedInventory(player);
            player.closeInventory();
            require(closedMenus==1,"close the current player's menu on the server thread");
            require(CompletableFuture.supplyAsync(()->{
                try { player.closeInventory(); return false; }
                catch (IllegalStateException expected) { return true; }
            }).get(2,TimeUnit.SECONDS) && closedMenus==1,"async close cannot reach the native menu");
            chatBoundaries(bridge,player);
            var limited=chat(bridge,"soil-chat-only-me");
            require(!limited.cancelled(),"A supported chat recipient set must be delivered");
            require(limited.targets().players().keySet().equals(Set.of(user)) && limited.targets().console()==null,
                    "player-only audience");
            var consoleOnly=chat(bridge,"soil-chat-only-console").targets();
            require(consoleOnly.players().isEmpty() && consoleOnly.console()!=null,"console-only audience");
            var rendered=chat(bridge,"soil-chat-render").targets();
            require(rendered.players().get(user).rendered().contains("View-SoilTester") &&
                    rendered.console().rendered().contains("View-console"),"per-viewer rendering");
            var secret=chat(bridge,"soil-chat-render-private").targets();
            require(secret.players().size()==1 && secret.players().get(user).rendered().contains("Private SoilTester")
                    && secret.console()==null,"no log fallback");
            require(chat(bridge,"soil-chat-render-failure").cancelled(),"renderer rejected after an earlier viewer");
            require(chat(bridge,"soil-chat-render-null").cancelled(),"null renderer result");
            require(chat(bridge,"soil-chat-render-large").cancelled(),"oversized renderer result");
            require(chat(bridge,"soil-chat-no-viewers").cancelled(),"empty audience");
            require(chat(bridge,"soil-chat-foreign").cancelled(),"unknown audience");
            require(chat(bridge,"soil-chat-paper-muted").cancelled(),"cancellation");
            require(chat(bridge,"soil-chat-keep").targets()==null,"unmodified delivery remains native");
            require(ChatEvents.charge(7,"界😀")==0 && ChatEvents.charge(6,"界😀")<0,
                    "render budget counts encoded bytes");
            require(ChatEvents.charge(65536,"x".repeat(65536))<0 && ChatEvents.charge(65535,"x".repeat(65535))==0,
                    "per-viewer render limit");
            var a=new String("viewer");
            require(ChatEvents.subset(List.of(a),List.of(a)) && !ChatEvents.subset(List.of(a),List.of(new String("viewer")))
                    && !ChatEvents.subset(List.of(a),List.of(a,a)),"identity and duplicate recipient checks");
            try {
                limited.targets().players().clear();
                throw new AssertionError("mutable delivery plan");
            } catch (UnsupportedOperationException expected) { require(true,"immutable plan"); }
            require(has("WITNESS adventure SoilTester") && has("WITNESS join SoilTester"),"player join");
            require(bridge.allowed(user,false,"soilhello"),"default permission");
            var hello=Bukkit.getPluginCommand("soilhello");
            var admin=Bukkit.getPluginCommand("soiladmincheck");
            require(hello!=null && admin!=null && admin!=hello && admin==Bukkit.getPluginCommand("soilwelcome:soiladmincheck")
                    && admin.getName().equals("soiladmincheck"),"descriptor primary replaces its earlier alias");
            require(Bukkit.getPluginCommand("soilplugins")==null && Bukkit.getPluginCommand("soilwelcome:soilplugins")==hello,
                    "reserved root keeps only the namespaced plugin alias");
            require(!bridge.allowed(user,false,"soiladmincheck"),"player has no operator permission");
            require(bridge.allowed(null,true,"soiladmincheck"),"console permission");
            bridge.command(sender,"soiladmincheck",new String[0]);
            require(!has("WITNESS admin SoilTester"),"no permission bypass");
            require(bridge.command(console,"soiladmincheck",new String[0]) && has("WITNESS admin CONSOLE"),"admin");
            require(bridge.command(sender,"shellotest",new String[]{"a","b"}) && has("Hello SoilTester a|b online=1"),"command args");
            require(bridge.command(sender,"soilspigot",new String[0])&&has("WITNESS spigot SoilTester"),"Spigot messages");
            require(bridge.complete(sender,"soilhello",new String[]{"p"}).equals(List.of("ping","pong")),"tab completion");
            var spigot=Bukkit.getPluginCommand("soilspigot");
            require(spigot!=null && spigot!=hello && spigot==Bukkit.getPluginCommand("soilspigot:soilspigot")
                    && Bukkit.getPluginCommand("soilwelcome:soilspigot")==hello,"foreign primary preserves namespaced alias");
            require(bridge.complete(sender,"soilwelcome:soilspigot",new String[]{"p"}).equals(List.of("ping","pong"))
                    && bridge.complete(sender,"soilwelcome:soiladmincheck",new String[]{"p"}).isEmpty(),
                    "namespaced completion uses the winning command and its permission");
            var commandMap=((PluginRuntime)bridge).commands;
            var fallback=org.bukkit.command.PluginCommandYamlParser.parse(spigot.getPlugin()).get(0);
            require(!commandMap.register("soilhello","soilspigot",fallback) && Bukkit.getPluginCommand("soilhello")==hello
                    && Bukkit.getPluginCommand("soilspigot:soilhello")==fallback,"first primary keeps the plain label");
            commandMap.remove(hello.getPlugin());
            require(Bukkit.getPluginCommand("soilhello")==null && !bridge.labels().contains("soilhello")
                    && Bukkit.getPluginCommand("soilspigot:soilhello")==fallback && fallback.getLabel().equals("soilspigot:soilhello"),
                    "removing the winner leaves the other primary namespaced");
            require(commandMap.register("soilwelcome",hello) && commandMap.register("soilwelcome",admin)
                    && Bukkit.getPluginCommand("soilhello")==hello && Bukkit.getPluginCommand("soiladmincheck")==admin
                    && Bukkit.getPluginCommand("soilspigot:soilhello")==fallback,"returning owner reclaims its primary labels");
            commandMap.remove(spigot.getPlugin());
            require(Bukkit.getPluginCommand("soilspigot")==hello && Bukkit.getPluginCommand("soilspigot:soilspigot")==null
                    && Bukkit.getPluginCommand("soilspigot:soilhello")==null
                    && bridge.complete(sender,"soilspigot",new String[]{"p"}).equals(List.of("ping","pong")),
                    "owner cleanup restores displaced alias");
            require(commandMap.register(spigot.getPlugin().getName(),spigot) && Bukkit.getPluginCommand("soilspigot")==spigot
                    && !commandMap.register("soilhello","soilspigot",fallback) && Bukkit.getPluginCommand("soilhello")==hello
                    && Bukkit.getPluginCommand("soilspigot:soilhello")==fallback,"returning competitor reclaims only the alias");
            for(int x=7;x<=8;x++) {
                var result=bridge.breaking(user,new Position("minecraft:overworld",x,70,0,0,0),3);
                require(result.cancelled()==(x==7) && result.experience()==3,"break cancellation and XP");
            }
            require(has("WITNESS protected STONE") && has("WITNESS allowed 8"),"event listeners");
            for (int i=0;i<16;i++) cycle(bridge);
            long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(3);
            while (!has("WITNESS async-to-owner") && System.nanoTime()<deadline) { Thread.sleep(2); cycle(bridge); }
            require(has("WITNESS sync") && has("WITNESS async-to-owner") && has("WITNESS three"),"scheduled work");
            require(!has("WITNESS leaked") && has("WITNESS paper global") && has("WITNESS entity SoilTester") && has("WITNESS actionbar"),"scope");
            require(Bukkit.getScheduler().getPendingTasks().isEmpty(),"no tasks left");
            var op = Bukkit.getPluginManager().getPlugin("SoilWelcome");
            var result = new CompletableFuture<Boolean>();
            Bukkit.getScheduler().runTaskAsynchronously(op,()-> {
                try { player.getWorld().getBlockAt(0,70,0).setType(Material.GLASS); result.complete(false); }
                catch (IllegalStateException expected) { result.complete(true); }
                catch (Throwable t) { result.completeExceptionally(t); }
            });
            for (int i=0; !result.isDone()&&i<200; i++) { cycle(bridge); Thread.sleep(2); }
            require(result.get(1,TimeUnit.SECONDS),"async world access blocked");
            var target=new Location(world,513.5,70,7.5);
            var async=player.teleportAsync(target);
            target.setX(4);
            require(!async.isDone() && delayed.size()==1 && teleports.isEmpty(),"teleport returns before terrain");
            delayed.remove(0).complete(true);
            require(async.join() && teleports.size()==1 && teleports.get(0).x()==513.5,"snapshot mutable destination");
            var cancel=player.teleportAsync(new Location(world,516,70,7.5));
            require(cancel.cancel(false),"cancel a waiting teleport");
            delayed.remove(0).complete(true);
            require(teleports.size()==1,"cancelled teleport has no movement");
            var offThread=CompletableFuture.supplyAsync(()->player.teleportAsync(new Location(world,517,70,7.5)))
                    .get(3,TimeUnit.SECONDS);
            require(!offThread.isDone()&&delayed.isEmpty(),"worker only enqueues teleport");
            cycle(bridge);
            require(delayed.size()==1,"owner requests target");
            var ownerCheck=offThread.thenApply(ok->ok&&primary());
            delayed.remove(0).complete(true);
            require(ownerCheck.join() && teleports.size()==2,"worker request completes on owner");
            var invalid=player.teleportAsync(new Location(world,Double.NaN,70,7.5));
            require(invalid.isCompletedExceptionally() && delayed.isEmpty(),"reject invalid target before loading");
            var broken=player.teleportAsync(new Location(world,518,70,1));
            delayed.remove(0).completeExceptionally(new TimeoutException("terrain"));
            require(broken.isCompletedExceptionally()&&teleports.size()==2,"forward timeout without teleporting");
            var leaving=player.teleportAsync(new Location(world,519,70,0));
            var pendingMove=delayed.remove(0);
            int beforeRefresh=commandRefreshes;
            player.updateCommands();
            require(commandRefreshes==beforeRefresh+1,"active player receives command refresh");
            require(CompletableFuture.supplyAsync(()->{
                try { player.updateCommands(); return false; }
                catch (IllegalStateException expected) { return true; }
            }).get(2,TimeUnit.SECONDS) && commandRefreshes==beforeRefresh+1,"worker cannot send command tree");
            bridge.quit(user);
            player.updateCommands();
            require(commandRefreshes==beforeRefresh+1,"ignore delayed command refresh after quit");
            pendingMove.complete(true);
            require(!leaving.join() && teleports.size()==2,"retired login cannot receive delayed movement");
            require(has("WITNESS quit SoilTester"),"player quit");
            var replacement=Bukkit.getPlayer(user);
            require(replacement!=null && replacement!=player && !player.isOnline(),"separate login wrappers");
            player.updateCommands();
            require(commandRefreshes==beforeRefresh+1,"old refresh cannot target the same account's new connection");
            replacement.updateCommands();
            require(commandRefreshes==beforeRefresh+2,"new session can refresh its own commands");
            try { player.closeInventory(); throw new AssertionError("stale menu close"); }
            catch (IllegalStateException expected) { require(closedMenus==1,"retired player cannot close the new menu"); }
            replacement.closeInventory();
            require(closedMenus==2,"the new player may close its own menu");
            var granted=replacement.addAttachment(op,"soil.test.fresh",true);
            require(replacement.isPermissionSet("soil.test.fresh") && replacement.hasPermission("soil.test.fresh"),
                    "new login receives its own attachment");
            require(!player.isPermissionSet("soil.test.fresh") && !player.hasPermission("soil.test.fresh"),
                    "retired wrapper cannot see a new login's permission");
            granted.remove();
            chestCloses(bridge,replacement);
            bridge.quit(user);
            for (int i=0;i<128;i++) world.getChunkAtAsync(32,i).cancel(false);
            require(delayed.size()==128 && world.getChunkAtAsync(32,128).isCompletedExceptionally(),
                    "a cancelled caller cannot exceed the in-flight native chunk limit");
            delayed.get(0).complete(true);
            var outstanding=world.getChunkAtAsync(32,129);
            require(!outstanding.isDone() && delayed.size()==129,"account for native completion");
            bridge.close();
            require(outstanding.isCancelled(),"shutdown cancels outstanding chunk futures");
            delayed.forEach(f->f.complete(true));
            require(has("WITNESS disable") && Bukkit.getScheduler().getPendingTasks().isEmpty(),"shutdown");
        } finally {
            bridge.close();
            Logger.getLogger("").removeHandler(watcher);
        }
        System.out.println("PASS "+checks+" plugin checks, actual Bukkit, Spigot and Paper API classes");
    }
    public static void main(String[] args) throws Exception {
        var out=Path.of(args[0]);
        var dir=Files.createTempDirectory(out,"test-server-");
        Files.createDirectory(dir.resolve("plugins"));
        Files.createDirectory(dir.resolve("config"));
        Files.writeString(dir.resolve("config/soil-plugin-nodes.txt"),"SoilWelcome test.declared\nAbsent absent.node\n");
        for (var name:List.of("bukkit","spigot","paper","broken"))
            Files.copy(out.resolve("test-"+name+".jar"),dir.resolve("plugins/"+name+".jar"));
        new BridgeTest(dir).run();
    }
}

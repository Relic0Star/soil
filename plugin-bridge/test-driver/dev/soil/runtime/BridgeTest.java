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
    public int tick() { return age; }
    public long[] tickTimes() { return new long[]{25_000_000L,45_000_000L}; }
    public void message(UUID id,String json,boolean overlay) { require(user.equals(id)&&primary(),"sender"); messages.add(json); }
    public void console(String line) { messages.add(line); }
    public void kick(UUID id,String json) { throw new AssertionError("kick"); }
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
    public String block(Position p) { return "minecraft:stone"; }
    public boolean setBlock(Position p,String name,boolean physics) { throw new AssertionError("mutation"); }
    public boolean loaded(Position p) { return true; }
    public boolean dispatch(UUID id,String line) { throw new AssertionError("unexpected dispatch "+line); }
    public void commands(Set<String> names) { labels=Set.copyOf(names); }
    void require(boolean value,String why) {
        if (!value) throw new AssertionError(why+" messages="+messages);
        checks++;
    }
    boolean has(String value) { return messages.stream().anyMatch(s->s.contains(value)); }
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
            var player=Bukkit.getPlayer(user);
            require(player!=null && player==Bukkit.getPlayerExact("SoilTester"),"canonical player");
            require(!Bukkit.spigot().getConfig().getBoolean("settings.bungeecord",true),"direct Spigot connection");
            var world=player.getWorld();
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
            require(has("WITNESS adventure SoilTester") && has("WITNESS join SoilTester"),"player join");
            require(bridge.allowed(user,false,"soilhello"),"default permission");
            require(!bridge.allowed(user,false,"soiladmincheck"),"player has no operator permission");
            require(bridge.allowed(null,true,"soiladmincheck"),"console permission");
            bridge.command(sender,"soiladmincheck",new String[0]);
            require(!has("WITNESS admin SoilTester"),"no permission bypass");
            require(bridge.command(console,"soiladmincheck",new String[0]) && has("WITNESS admin CONSOLE"),"admin");
            require(bridge.command(sender,"shellotest",new String[]{"a","b"}) && has("Hello SoilTester a|b online=1"),"command args");
            require(bridge.command(sender,"soilspigot",new String[0])&&has("WITNESS spigot SoilTester"),"Spigot messages");
            require(bridge.complete(sender,"soilhello",new String[]{"p"}).equals(List.of("ping","pong")),"tab completion");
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
            bridge.quit(user);
            pendingMove.complete(true);
            require(!leaving.join() && teleports.size()==2,"retired login cannot receive delayed movement");
            require(has("WITNESS quit SoilTester"),"player quit");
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

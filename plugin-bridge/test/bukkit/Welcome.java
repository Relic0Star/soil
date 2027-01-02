package check.welcome;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.command.*;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.inventory.*;
import org.bukkit.event.player.*;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryView;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

public final class Welcome extends JavaPlugin implements Listener {
    public Runnable enableHook;
    private CountDownLatch stopHandoff;
    private int nativeChestCloses;
    private GuiWitness gui;
    private SharedMenu shared;
    private ReentrantMenu reentrant;
    private RefillMenu refill;
    private Inventory toss;
    private int tossCloses;
    private dev.soil.api.Soil.Subscription reclose;
    private void owner() {
        if (!Bukkit.isPrimaryThread()) throw new AssertionError("owner");
    }
    @Override public void onLoad() {
        owner();
        if (getPlugin(getClass()) != this) throw new AssertionError("class loader");
        getLogger().info("WITNESS load");
    }
    private boolean commandRefreshInstalled;
    @Override public void onEnable() {
        owner();
        if (enableHook!=null) enableHook.run();
        saveDefaultConfig();
        if (!"Hello".equals(getConfig().getString("greeting"))) throw new AssertionError("configuration");
        getServer().getPluginManager().registerEvents(this, this);
        if (Boolean.getBoolean("soilcheck.clicks")) {
            CommandPermissionProbe.install(this);
            if (!commandRefreshInstalled) {
                CommandRefreshProbe.install(this);
                commandRefreshInstalled=true;
            }
            getServer().getPluginManager().registerEvents(new BlockCallbackProbe(this),this);
            getServer().getPluginManager().registerEvents(new BreakDropsProbe(this),this);
            getServer().getPluginManager().registerEvents(new PickupProbe(this),this);
            getServer().getPluginManager().registerEvents(new DropProbe(this),this);
            getServer().getPluginManager().registerEvents(new SwapProbe(this),this);
            getServer().getPluginManager().registerEvents(new ForgeHandProbe(this),this);
            getServer().getPluginManager().registerEvents(new SleepProbe(this),this);
            getServer().getPluginManager().registerEvents(new RespawnProbe(this),this);
            nativeChestCloses=0;
            getServer().getPluginManager().registerEvent(InventoryCloseEvent.class,this,EventPriority.NORMAL,
                    (listener,event)->nativeChestClose((InventoryCloseEvent)event),this);
        }
        getCommand("soilhello").setExecutor(this);
        getCommand("soilhello").setTabCompleter((s,c,l,a) -> java.util.List.of("ping", "pong"));
        getServer().getScheduler().runTaskLater(this, () -> {
            owner();
            getLogger().info("WITNESS sync");
        }, 2);
        getServer().getScheduler().runTaskAsynchronously(this, () -> {
            if (Bukkit.isPrimaryThread()) throw new AssertionError("async owner");
            Bukkit.getScheduler().runTask(this, () -> {
                owner();
                getLogger().info("WITNESS async-to-owner");
            });
        });
        int n = getConfig().getInt("boots") + 1;
        getConfig().set("boots", n);
        saveConfig();
        getLogger().info("WITNESS enable " + n);
    }
    @Override public boolean onCommand(CommandSender sender, Command cmd, String alias, String[] args) {
        owner();
        if (Boolean.getBoolean("soilcheck.clicks") && cmd.getName().equals("soilhello") &&
                sender instanceof Player player && player.getName().equals("SoilTester") &&
                args.length==2 && args[0].equals("xpcheck")) {
            ExperienceProbe.command(this,player,args[1]);
            return true;
        }
        if (Boolean.getBoolean("soilcheck.clicks") && cmd.getName().equals("soilhello") &&
                sender instanceof Player player && player.getName().equals("SoilTester") &&
                args.length>=2) {
            switch (args[0]) {
                case "nativechest" -> { NativeChestProbe.command(this,player,args);return true; }
                case "nativeviewers" -> { NativeViewersProbe.command(this,player,args);return true; }
                case "hopperpickup" -> { HopperPickupProbe.command(this,player,args);return true; }
                case "hoppermove" -> { HopperMoveProbe.command(this,player,args);return true; }
                case "bucketprobe" -> { BucketProbe.command(this,player,args);return true; }
                case "entityprobe" -> { EntityUseProbe.command(this,player,args);return true; }
                case "moveprobe" -> { MoveProbe.command(this,player,args);return true; }
            }
        }
        if (Boolean.getBoolean("soilcheck.registry") && cmd.getName().equals("soilhello") &&
                sender instanceof Player player && player.getName().equals("SoilTester") &&
                args.length==1 && args[0].equals("slashprobe")) {
            SlashCommandProbe.start(this,player);
            return true;
        }
        if (Boolean.getBoolean("soilcheck.clicks") && cmd.getName().equals("soilhello") &&
                sender instanceof Player player && player.getName().equals("SoilTester") &&
                args.length==1 && args[0].equals("treepermission")) {
            CommandPermissionProbe.start(this,player);
            return true;
        }
        if (Boolean.getBoolean("soilcheck.clicks") && cmd.getName().equals("soilhello") &&
                sender instanceof Player player && player.getName().equals("SoilTester") &&
                (args.length==1 || (args.length==2 && args[1].equals("reenter"))) && args[0].equals("dimensionprobe")) {
            if (args.length==1) DimensionCommandProbe.start(this,player);
            else DimensionCommandProbe.reenter(this,player);
            return true;
        }
        if (Boolean.getBoolean("soilcheck.clicks") && cmd.getName().equals("soilhello") &&
                sender instanceof Player player && player.getName().equals("SoilTester") &&
                args.length==1 && args[0].equals("tree")) {
            CommandTreeProbe.start(this,player);
            return true;
        }
        if (Boolean.getBoolean("soilcheck.clicks") && cmd.getName().equals("soilhello") &&
                sender instanceof Player player && player.getName().equals("SoilTester") &&
                args.length==1 && (args[0].equals("held") || args[0].equals("heldforge"))) {
            if (args[0].equals("held")) HeldProbe.start(this,player);
            else HeldProbe.forge(this,player);
            return true;
        }
        if (Boolean.getBoolean("soilcheck.clicks") && cmd.getName().equals("soilhello") &&
                sender instanceof Player player && player.getName().equals("SoilTester") &&
                player.getGameMode()==GameMode.SURVIVAL && args.length==1 &&
                (args[0].equals("refill") || args[0].equals("refilldone"))) {
            if (args[0].equals("refill")) {
                if (refill==null) refill=new RefillMenu(this,player);
                refill.open(player);
            } else {
                if (refill==null) throw new AssertionError("No active refill test");
                refill.finish(player);
                refill=null;
            }
            return true;
        }
        if (Boolean.getBoolean("soilcheck.clicks") && cmd.getName().equals("soilhello") &&
                sender instanceof Player player && player.getName().equals("SoilTester") && args.length==1 &&
                java.util.Set.of("reentryopen","reentryagain","reentrydone").contains(args[0])) {
            if (reentrant==null) reentrant=new ReentrantMenu(this,player);
            reentrant.command(args[0]);
            if (args[0].equals("reentrydone")) reentrant=null;
            return true;
        }
        if (Boolean.getBoolean("soilcheck.clicks") && cmd.getName().equals("soilhello") &&
                sender instanceof Player player && player.getName().equals("SoilTester") && args.length==1 &&
                (args[0].equals("share") || args[0].equals("shareend"))) {
            if (args[0].equals("share")) {
                if (shared!=null) throw new AssertionError("Duplicate shared menu");
                shared=new SharedMenu(this,player,java.util.Objects.requireNonNull(Bukkit.getPlayerExact("SoilAudience")));
                shared.open();
            } else {
                shared.finish();
                shared=null;
            }
            return true;
        }
        if (Boolean.getBoolean("soilcheck.clicks") && cmd.getName().equals("soilhello") &&
                sender instanceof Player player && player.getName().equals("SoilTester") &&
                args.length==1 && args[0].equals("toss")) {
            if (toss==null) {
                toss=Bukkit.createInventory(null,9,"Soil Toss");
                toss.setItem(0,new ItemStack(Material.EMERALD));
                toss.setItem(1,new ItemStack(Material.AMETHYST_SHARD,2));
                reclose=dev.soil.api.Soil.plugin(this).listen("reclose",(source,data)->{
                    owner();
                    String phase=tossCloses==0 ? "slot" : "cursor";
                    if (!source.equals("mod:soilcheck") || tossCloses>=2 ||
                            Bukkit.getPlayer(player.getUniqueId())!=player || player.getGameMode()!=GameMode.SURVIVAL ||
                            !new String(data,java.nio.charset.StandardCharsets.UTF_8).equals(player.getUniqueId()+" "+phase))
                        throw new AssertionError("Unexpected nested toss close");
                    // Forge is already closing this exact menu. Its LOWEST listener
                    // still has to publish the final items and deliver the close.
                    if (toss.getItem(0)!=null || (tossCloses==0 ?
                            !new ItemStack(Material.AMETHYST_SHARD,2).equals(toss.getItem(1)) : !toss.isEmpty()))
                        throw new AssertionError("Stale contents in early native Close");
                    try {
                        toss.setItem(2,new ItemStack(Material.DIAMOND));
                        throw new AssertionError("Write accepted before pending close settled");
                    } catch (IllegalStateException denied) {
                        if (!denied.getMessage().contains("awaiting native close")) throw denied;
                    }
                    player.closeInventory();
                    getLogger().info("WITNESS reclose "+phase);
                    return data;
                });
            }
            if (tossCloses>=3 || !toss.getViewers().isEmpty() || player.openInventory(toss)==null)
                throw new AssertionError("Cannot open toss inventory");
            return true;
        }
        if (Boolean.getBoolean("soilcheck.clicks") && cmd.getName().equals("soilhello") &&
                sender instanceof Player player && player.getName().equals("SoilTester") && args.length==1 &&
                java.util.Set.of("guicancel","gui","guiclose","guisplit","guiclone","guireset").contains(args[0])) {
            if (gui==null) {
                gui=new GuiWitness(player);
                getServer().getPluginManager().registerEvents(gui,this);
            }
            if (gui.player!=player) throw new AssertionError("Stale GUI session");
            gui.command(args[0]);
            return true;
        }
        if (sender instanceof ConsoleCommandSender && Boolean.getBoolean("soilcheck.safeStop") &&
                args.length==2 && args[0].equals("checkSafeStop")) {
            if (args[1].equals("hold") && stopHandoff==null) {
                var gate=stopHandoff=new CountDownLatch(1);
                var scheduler=Bukkit.getScheduler();
                var worker=scheduler.runTaskAsynchronously(this,()->{
                    if (Bukkit.isPrimaryThread()) throw new AssertionError("worker ran inline");
                    getLogger().info("WITNESS stop worker entered");
                    scheduler.runTaskLater(this,()->getLogger().info("WITNESS stop 65 ticks"),65);
                    try {
                        if (!gate.await(30,TimeUnit.SECONDS)) throw new AssertionError("stop worker timed out");
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new AssertionError("stop worker interrupted",e);
                    }
                    scheduler.runTask(this,()->{
                        owner();
                        getLogger().info("WITNESS stop owner returned");
                    });
                });
                getLogger().info("WITNESS stop worker id="+worker.getTaskId());
            } else if (args[1].equals("release") && stopHandoff!=null && stopHandoff.getCount()==1) {
                getLogger().info("WITNESS stop worker released");
                stopHandoff.countDown();
            } else throw new AssertionError("invalid stop handoff");
            return true;
        }
        if (sender instanceof ConsoleCommandSender && Boolean.getBoolean("soilcheck.safeStop") &&
                args.length==1 && args[0].equals("checkSafeStop")) {
            for (String action:new String[]{"status","start","cancel"})
                if (Bukkit.dispatchCommand(sender,"soilsafestop "+action))
                    throw new AssertionError("Forwarded safe stop command "+action);
            getLogger().info("WITNESS safe stop plugin dispatch denied");
            return true;
        }
        if (sender instanceof ConsoleCommandSender && args.length==1 && args[0].equals("checkEssentials")) {
            try {
                var plugin=Bukkit.getPluginManager().getPlugin("Essentials");
                var state=plugin.getClass().getMethod("getServerStateProvider").invoke(plugin);
                if (!Boolean.FALSE.equals(state.getClass().getMethod("isStopping").invoke(state)))
                    throw new AssertionError("server should be running");
                var provider=plugin.getClass().getMethod("getFormattedCommandAliasProvider").invoke(plugin);
                var sample=new FormattedCommandAlias("example",new String[]{"say $1"});
                var lines=provider.getClass().getMethod("createCommands",FormattedCommandAlias.class,
                        CommandSender.class,String[].class).invoke(provider,sample,sender,new String[]{"hello"});
                if (!java.util.List.of("say hello").equals(lines)) throw new AssertionError("alias expansion "+lines);
                sender.sendMessage("WITNESS Essentials running and alias expanded");
            } catch (ReflectiveOperationException e) { throw new IllegalStateException(e); }
        } else if (cmd.getName().equals("soiladmincheck")) {
            sender.sendMessage("WITNESS admin " + sender.getName());
        } else sender.sendMessage(getConfig().getString("greeting") + " " + sender.getName()
                + " " + String.join("|",args) + " online=" + Bukkit.getOnlinePlayers().size());
        return true;
    }
    @EventHandler public void join(PlayerJoinEvent event) {
        owner();
        var p = event.getPlayer();
        if (Bukkit.getPlayer(p.getUniqueId()) != p || !p.isOnline()) throw new AssertionError("identity");
        p.sendMessage("WITNESS join " + p.getName());
    }
    @EventHandler public void quit(PlayerQuitEvent event) {
        owner();
        if (gui!=null && gui.player==event.getPlayer()) forgetGui();
        if (refill!=null && refill.player==event.getPlayer()) { refill.stop();refill=null; }
        if (reclose!=null && event.getPlayer().getName().equals("SoilTester")) { reclose.close();reclose=null; }
        getLogger().info("WITNESS quit " + event.getPlayer().getName());
    }
    private void forgetGui() {
        HandlerList.unregisterAll(gui);
        gui=null;
    }
    // The protocol client starts after /clear. Never rewrite other inventory contents.
    private final class GuiWitness implements Listener {
        private final Player player;
        private Inventory top;
        private InventoryView view;
        private boolean cancelling,denied,splitProbe;
        private int opens,closes,clicks,drags;

        GuiWitness(Player player) { this.player=player; }
        private void witness(String message) { getLogger().info("WITNESS gui "+message); }
        private void item(ItemStack item,int amount) {
            if (amount==0 ? item!=null && item.getType()!=Material.AIR :
                    item==null || item.getType()!=Material.AMETHYST_SHARD || item.getAmount()!=amount)
                throw new AssertionError("Expected "+amount+" GUI shards, got "+item);
        }
        private void contents(boolean split) {
            for (int i=0;i<27;i++) item(top.getItem(i),split ? (i==1 || i==2 ? 3 : 0) : (i==0 ? 6 : 0));
            for (var stack:player.getInventory().getStorageContents()) item(stack,0);
        }
        private void command(String action) {
            switch (action) {
                case "guicancel" -> {
                    if (top!=null || denied) throw new AssertionError("Unexpected GUI cancellation");
                    top=Bukkit.createInventory(null,27,"Soil GUI");
                    cancelling=true;
                    try {
                        if (player.openInventory(top)!=null || !denied || !top.getViewers().isEmpty())
                            throw new AssertionError("Cancelled GUI opened");
                    } finally { cancelling=false; }
                    top=null;
                    witness("open cancelled");
                }
                case "gui" -> {
                    if (view!=null || opens!=closes || opens>=2) throw new AssertionError("Unexpected GUI open");
                    if (top==null) {
                        top=Bukkit.createInventory(null,27,"Soil GUI");
                        top.setItem(0,new ItemStack(Material.AMETHYST_SHARD,6));
                    }
                    contents(opens!=0);
                    var opened=player.openInventory(top);
                    if (opened==null || opened!=view || player.getOpenInventory()!=view ||
                            !top.getViewers().equals(java.util.List.of(player)))
                        throw new AssertionError("GUI open result or viewers");
                    witness("open "+opens);
                }
                case "guiclose" -> {
                    if (view==null || opens!=1 || closes!=0) throw new AssertionError("Unexpected GUI close");
                    player.closeInventory();
                    if (view!=null || closes!=1 || !top.getViewers().isEmpty())
                        throw new AssertionError("GUI not synchronously closed");
                }
                case "guisplit" -> {
                    if (view==null || opens!=2 || splitProbe) throw new AssertionError("Unexpected split fixture");
                    contents(true);
                    splitProbe=true;
                    top.setItem(0,new ItemStack(Material.HEART_OF_THE_SEA,63));
                    top.setItem(26,new ItemStack(Material.PHANTOM_MEMBRANE,2));
                    player.getInventory().setItem(9,new ItemStack(Material.HEART_OF_THE_SEA,2));
                    player.updateInventory();
                }
                case "guiclone" -> {
                    if (!splitProbe || view==null || player.getGameMode()!=GameMode.CREATIVE ||
                            !new ItemStack(Material.AMETHYST_SHARD,64).equals(view.getCursor()))
                        throw new AssertionError("Ordinary creative clone did not reach the cursor");
                    view.setCursor(null);
                    player.updateInventory();
                    getLogger().info("WITNESS clone control 64");
                }
                case "guireset" -> {
                    if (!denied || opens!=2 || closes!=2 || clicks!=3 || drags!=2 || view!=null ||
                            !top.getViewers().isEmpty()) throw new AssertionError("Incomplete GUI sequence");
                    contents(true);
                    forgetGui();
                    witness("reset");
                }
            }
        }
        private void check(InventoryEvent event) {
            owner();
            var current=event.getView();
            if (event.isAsynchronous() || current.getPlayer()!=player || Bukkit.getPlayer(player.getUniqueId())!=player ||
                    current.getBottomInventory()!=player.getInventory() || !current.getTitle().equals("Soil GUI") ||
                    top.getType()!=InventoryType.CHEST || top.getSize()!=27 || top.getHolder()!=null ||
                    (!(event instanceof InventoryOpenEvent) && current!=view))
                throw new AssertionError("Incorrect GUI view for "+event.getEventName());
        }
        @EventHandler public void open(InventoryOpenEvent event) {
            if (event.getInventory()!=top) return;
            check(event);
            if (view!=null || event.isCancelled()) throw new AssertionError("Unexpected GUI open event");
            if (cancelling) {
                if (denied) throw new AssertionError("Duplicate GUI open cancellation");
                event.setCancelled(true);
                denied=true;
            } else {
                view=event.getView();
                opens++;
            }
        }
        @EventHandler public void click(InventoryClickEvent event) {
            if (event.getInventory()!=top) return;
            check(event);
            if (splitProbe) {
                // The server may reject a split before or after dispatch. Never veto it here.
                if (event.getRawSlot()==27 && event.getClick()==ClickType.LEFT)
                    getLogger().info("WITNESS split pickup");
                return;
            }
            boolean shift=clicks==1, bottom=clicks==2;
            if (opens!=1 || clicks>=3 || event.isCancelled() || player.getOpenInventory()!=view ||
                    event.getRawSlot()!=(bottom ? 62 : 0) || event.getSlot()!=(bottom ? 8 : 0) ||
                    event.getClickedInventory()!=(bottom ? player.getInventory() : top) ||
                    event.getClick()!=(shift ? ClickType.SHIFT_LEFT : ClickType.LEFT) ||
                    event.getAction()!=(shift ? InventoryAction.MOVE_TO_OTHER_INVENTORY : InventoryAction.PICKUP_ALL))
                throw new AssertionError("Incorrect GUI click "+clicks);
            item(event.getCursor(),0);
            item(event.getCurrentItem(),6);
            item(top.getItem(0),bottom ? 0 : 6);
            item(player.getInventory().getItem(8),bottom ? 6 : 0);
            if (clicks++==0) event.setCancelled(true);
            witness(event.isCancelled() ? "click cancelled" : shift ? "shift allowed" : "pickup allowed");
        }
        @EventHandler public void drag(InventoryDragEvent event) {
            if (event.getInventory()!=top) return;
            check(event);
            var slots=java.util.Set.of(1,2);
            if (clicks!=3 || drags>=2 || event.isCancelled() || player.getOpenInventory()!=view ||
                    event.getType()!=DragType.EVEN || !event.getRawSlots().equals(slots) ||
                    !event.getNewItems().keySet().equals(slots))
                throw new AssertionError("Incorrect GUI drag "+drags);
            item(event.getOldCursor(),6);
            item(event.getCursor(),0);
            item(player.getInventory().getItem(8),0);
            for (int raw:slots) {
                item(top.getItem(raw),0);
                item(event.getNewItems().get(raw),3);
            }
            if (drags++==0) event.setCancelled(true);
            witness(event.isCancelled() ? "drag cancelled" : "drag allowed");
        }
        @EventHandler public void close(InventoryCloseEvent event) {
            if (event.getInventory()!=top) return;
            check(event);
            if (view==null || opens!=closes+1 || drags!=2) throw new AssertionError("Unexpected GUI close event");
            if (splitProbe) {
                var inv=player.getInventory();
                int slot=inv.first(Material.HEART_OF_THE_SEA);
                if (player.getGameMode()!=GameMode.SURVIVAL || slot<0 || inv.getItem(slot).getAmount()!=2 ||
                        !new ItemStack(Material.HEART_OF_THE_SEA,63).equals(top.getItem(0)) ||
                        !new ItemStack(Material.PHANTOM_MEMBRANE,2).equals(top.getItem(26)))
                    throw new AssertionError("Split fixture lost items on close");
                top.clear(0);
                top.clear(26);
                inv.clear(slot);
                splitProbe=false;
                getLogger().info("WITNESS split returned 63+2");
            }
            contents(true);
            view=null;
            witness("close "+(++closes));
        }
    }
    private void nativeChestClose(InventoryCloseEvent event) {
        owner();
        if (gui!=null && event.getInventory()==gui.top) return;
        var player=event.getPlayer();
        if (toss!=null && event.getInventory()==toss) {
            int n=++tossCloses;
            if (n>3 || !player.getName().equals("SoilTester") || toss.getItem(0)!=null ||
                    (n==1 ? !new ItemStack(Material.AMETHYST_SHARD,2).equals(toss.getItem(1)) : !toss.isEmpty()))
                throw new AssertionError("Stale toss contents at close "+n);
            getLogger().info("WITNESS toss close "+n);
            if (n==3 && reclose!=null) { reclose.close();reclose=null; }
            return;
        }
        if (!player.getName().equals("SoilTester") || player.getGameMode()!=GameMode.SPECTATOR) return;
        int number=++nativeChestCloses;
        int size=number==1 ? 27 : 54;
        if (number>2) throw new AssertionError("Duplicate spectator chest close");
        var view=event.getView();
        var top=event.getInventory();
        var bottom=view.getBottomInventory();
        if (event.isAsynchronous() || Bukkit.getPlayer(player.getUniqueId())!=player || view.getPlayer()!=player
                || player.getOpenInventory()!=view || top!=view.getTopInventory() ||
                top.getType()!=InventoryType.CHEST || top.getSize()!=size
                || bottom!=player.getInventory() || bottom.getType()!=InventoryType.PLAYER || bottom.getHolder()!=player)
            throw new AssertionError("Incorrect spectator chest view");
        var location=top.getLocation();
        if (location==null || location.getWorld()!=player.getWorld() || location.getY()!=64 ||
                location.getX()!=(number==1 ? 10 : 7.5) || location.getZ()!=(number==1 ? 2 : 3))
            throw new AssertionError("Incorrect chest location");
        if (size==54 && (!view.getTitle().equals("Right") ||
                top.getItem(0).getType()!=org.bukkit.Material.DIAMOND || top.getItem(0).getAmount()!=7 ||
                top.getItem(53).getType()!=org.bukkit.Material.APPLE || top.getItem(53).getAmount()!=3))
            throw new AssertionError("Incorrect double chest order or title");
        player.closeInventory();
        // Dispatch isolates listener exceptions, so check again after the nested call returns.
        if (nativeChestCloses!=number) throw new AssertionError("Reentrant spectator chest close");
        getLogger().info("WITNESS native chest close "+size);
    }
    @EventHandler(priority=EventPriority.LOWEST) public void protect(BlockBreakEvent event) {
        owner();
        if (event.getBlock().getX()==7) {
            event.setCancelled(true);
            getLogger().info("WITNESS protected " + event.getBlock().getType());
        }
    }
    @EventHandler(ignoreCancelled=true) public void ignored(BlockBreakEvent event) {
        if (event.getBlock().getX()==7) throw new AssertionError("cancelled event");
        var b=event.getBlock();
        if (BreakDropsProbe.matches(event) || Boolean.getBoolean("soilcheck.clicks") &&
                b.getX()==20 && b.getY()==64 && b.getZ()==16) return;
        getLogger().info("WITNESS allowed " + event.getBlock().getX());
    }
    @Override public void onDisable() {
        owner();
        if (gui!=null) forgetGui();
        if (refill!=null) { refill.stop();refill=null; }
        if (reclose!=null) { reclose.close();reclose=null; }
        shared=null;
        reentrant=null;
        toss=null;
        tossCloses=0;
        getLogger().info("WITNESS disable");
    }
}

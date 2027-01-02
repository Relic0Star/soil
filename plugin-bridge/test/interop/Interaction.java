package check.interop;

import dev.soil.api.Soil;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.bukkit.Bukkit;
import org.bukkit.command.*;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.player.*;
import org.bukkit.permissions.PermissionAttachment;
import org.bukkit.plugin.java.JavaPlugin;

public final class Interaction extends JavaPlugin implements Listener {
    private final java.util.concurrent.CountDownLatch preLoginGate=new java.util.concurrent.CountDownLatch(1);
    private Soil.Endpoint endpoint;
    private PreviewProbe preview;
    private SessionExit sessionExit;
    private final Map<UUID,PermissionAttachment> grants=new HashMap<>();
    private static byte[] bytes(String text) { return text.getBytes(StandardCharsets.UTF_8); }
    private static String text(byte[] data) { return new String(data,StandardCharsets.UTF_8); }
    public void onEnable() {
        // SoilInterop -> SoilSpigot -> SoilWelcome. No direct import of the
        // last plugin and no service registration for this implementation.
        try {
            var welcome=Class.forName("check.welcome.Welcome",false,getClass().getClassLoader());
            if (welcome!=Bukkit.getPluginManager().getPlugin("SoilWelcome").getClass())
                throw new AssertionError("Different identities for the shared type");
            getLogger().info("WITNESS transitive dependency SoilWelcome");
        } catch (ClassNotFoundException failure) { throw new AssertionError(failure); }
        endpoint=Soil.plugin(this);
        if (Boolean.getBoolean("soilcheck.clicks")) sessionExit=new SessionExit(this,endpoint);
        if (Boolean.getBoolean("soilcheck.clicks")) endpoint.denyBlockChangesWhen(this::blockChange);
        if (Boolean.getBoolean("soilcheck.clicks")) endpoint.denyBlockClicksWhen(click->{
            if (click.z()==16 && click.y()==63 && (click.x()==19 || click.x()==23)) {
                if (!Bukkit.isPrimaryThread() || !click.nativeOnly() || !click.offHand() || !click.rightClick() ||
                        !click.world().equals("minecraft:overworld") || !click.block().equals("minecraft:stone") ||
                        !click.item().equals("minecraft:glass") || click.amount()!=2 || !click.face().equals("UP") ||
                        !Objects.requireNonNull(Bukkit.getPlayer(click.player())).getName().equals("SoilTester"))
                    throw new AssertionError("Native offhand click "+click);
                getLogger().info("WITNESS callback native click "+click.x());
                return false;
            }
            if (!click.item().equals("minecraft:granite") || click.z()!=-1) return false;
            if (!Bukkit.isPrimaryThread() || !click.nativeOnly() || !click.rightClick() || click.offHand()
                    || !click.world().equals("minecraft:overworld") || Bukkit.getPlayer(click.player())==null
                    || !click.block().equals("minecraft:stone") || click.y()!=63 || !click.face().equals("UP")
                    || click.amount()!=3 || click.x()<9 || click.x()>10) throw new AssertionError("Native item context");
            boolean denied=click.x()==10;
            getLogger().info("WITNESS click native "+(denied?"deny":"allow"));
            return denied;
        });
        endpoint.listen("reply",(sender,data)->{
            if (!sender.equals("mod:soilcheck") || !Bukkit.isPrimaryThread()) throw new AssertionError("Source");
            return bytes("plugin:"+text(data));
        });
        Bukkit.getPluginManager().registerEvents(this,this);
        try {
            if (!endpoint.channels().contains(new Soil.Channel("mod:soilcheck/echo",false)) ||
                    !endpoint.permissionLinks().contains(new Soil.PermissionLink("soilcheck.denied","soilcheck.denied",Soil.PermissionKind.NATIVE)))
                throw new AssertionError("Missing native routes");
            getLogger().info("WITNESS discovered mod channel and permission links");
            String answer=text(endpoint.call("mod:soilcheck/echo",bytes("ready")));
            if (!answer.equals("mod:ready")) throw new AssertionError(answer);
            getLogger().info("WITNESS plugin-to-mod "+answer);
        } catch (Exception e) { throw new IllegalStateException(e); }
    }
    private boolean blockChange(Soil.BlockChange change) {
        var blocks=change.blocks();
        boolean granite=blocks.stream().anyMatch(b->b.x()==9 && b.y()==64 && b.z()==-1);
        if (!granite && blocks.stream().noneMatch(b->(b.x()==5 || b.x()==6) &&
                (b.y()==64 || b.y()==65) && b.z()==-2)) return false;
        if (!Bukkit.isPrimaryThread() || !change.world().equals("minecraft:overworld") ||
                !Objects.requireNonNull(Bukkit.getPlayer(change.player())).getName().equals("SoilTester"))
            throw new AssertionError("Block change context "+change);
        if (granite) {
            // The hand has a Forge capability. Both block registry entries are vanilla.
            if (change.action()!=Soil.BlockAction.PLACE || !blocks.equals(List.of(
                    new Soil.BlockDelta(9,64,-1,"minecraft:air","minecraft:granite",false))))
                throw new AssertionError("Native item placement "+change);
            getLogger().info("WITNESS change granite allow");
            return false;
        }
        int x=blocks.get(0).x();
        if (x!=5 && x!=6) throw new AssertionError("Unexpected block group "+change);
        if (change.action()==Soil.BlockAction.PLACE) {
            // The floor click and the lower half are outside the protected cell.
            // The upper half alone must be enough to veto the entire transaction.
            // In the second denied use the upper block goes structure_void -> air -> door.
            // The rule must receive just two original-to-final deltas in either order.
            boolean repeated=x==5 && blocks.stream().anyMatch(b->b.before().equals("minecraft:light"));
            String lower=repeated ? "minecraft:light" : "minecraft:air";
            String upper=repeated ? "minecraft:structure_void" : "minecraft:air";
            if (blocks.size()!=2 || !blocks.contains(new Soil.BlockDelta(x,64,-2,lower,"minecraft:oak_door",false))
                    || !blocks.contains(new Soil.BlockDelta(x,65,-2,upper,"minecraft:oak_door",false)))
                throw new AssertionError("Incomplete door placement "+change);
            boolean deny=blocks.stream().anyMatch(b->b.x()==5 && b.y()==65 && b.z()==-2);
            getLogger().info("WITNESS change door "+x+(repeated?" repeated":"")+(deny?" deny":" allow"));
            return deny;
        }
        if (change.action()!=Soil.BlockAction.BREAK || !blocks.equals(List.of(
                new Soil.BlockDelta(x,64,-2,"soilcheck:probe_block",null,true))))
            throw new AssertionError("Native block break "+change);
        getLogger().info("WITNESS change probe "+x+(x==5?" deny":" allow"));
        return x==5;
    }
    @EventHandler public void negotiate(AsyncPlayerPreLoginEvent e) {
        if (Bukkit.isPrimaryThread()) throw new AssertionError("Pre-login on server thread");
        getLogger().info("WITNESS pre-login "+e.getName());
        if (Boolean.getBoolean("soilcheck.safeStop") && e.getName().equals("SoilDeparted")) {
            try {
                if (!preLoginGate.await(12,java.util.concurrent.TimeUnit.SECONDS))
                    throw new AssertionError("Pre-login test was not released");
            } catch (InterruptedException failure) {
                Thread.currentThread().interrupt();
                throw new AssertionError(failure);
            }
            getLogger().info("WITNESS pre-login released");
        }
        if (e.getName().equals("SoilRefused")) e.disallow(AsyncPlayerPreLoginEvent.Result.KICK_OTHER,"Soil refused this login");
    }
    @EventHandler public void login(PlayerLoginEvent e) {
        if (!Bukkit.isPrimaryThread()) throw new AssertionError("Login off server thread");
        getLogger().info("WITNESS login "+e.getPlayer().getName());
    }
    @EventHandler public void joined(PlayerJoinEvent e) {
        var p=e.getPlayer();
        var attachment=p.addAttachment(this);
        attachment.setPermission("soilcheck.build",true);
        attachment.setPermission("soilcheck.denied",false);
        attachment.setPermission("soilcheck.exported",true);
        attachment.setPermission("soilcheck.dynamic",true);
        attachment.setPermission("soil.missing",true);
        grants.put(p.getUniqueId(),attachment);
        p.sendMessage("WITNESS alias="+p.hasPermission("soil.mapped")+" direct="+p.hasPermission("soilcheck.granted")+
                " unresolved="+p.hasPermission("soil.missing"));
    }
    @EventHandler public void left(PlayerQuitEvent e) {
        grants.remove(e.getPlayer().getUniqueId());
        if (preview!=null && preview.player==e.getPlayer()) preview=null;
    }
    @Override public void onDisable() { preview=null; }
    @EventHandler public void chat(AsyncPlayerChatEvent e) {
        if (!e.getMessage().startsWith("soil-chat-")) return;
        if (!e.isAsynchronous() || Bukkit.isPrimaryThread() || !e.getRecipients().contains(e.getPlayer()))
            throw new AssertionError("Chat thread/recipients");
        switch(e.getMessage()) {
            case "soil-chat-muted" -> {
                e.setCancelled(true);
                getLogger().info("WITNESS bukkit muted");
            }
            case "soil-chat-legacy" -> e.setMessage("Bukkit edited");
            case "soil-chat-solo-reset" -> {
                if(e.getRecipients().size()!=1) throw new AssertionError("expected only the sender");
                e.getRecipients().clear();
                e.getRecipients().add(e.getPlayer());
                getLogger().info("WITNESS solo reset");
            }
            case "soil-chat-solo-filter" -> {
                if(e.getRecipients().removeIf(p->p!=e.getPlayer())) throw new AssertionError("unexpected other player");
                getLogger().info("WITNESS solo filter");
            }
            case "soil-chat-large-bukkit" -> {
                e.setMessage("Oversized Bukkit "+"x".repeat(65536));
                getLogger().info("WITNESS solo large Bukkit");
            }
            case "soil-chat-bukkit-private","soil-chat-reopen" -> e.getRecipients().removeIf(p->p!=e.getPlayer());
            case "soil-chat-permission" -> {
                e.setCancelled(true);
                UUID player=e.getPlayer().getUniqueId();
                try {
                    endpoint.hasPermission(player,"soil.mapped");
                    throw new AssertionError("Synchronous query on worker");
                } catch(IllegalStateException expected) {}
                endpoint.hasPermissionAsync(player,"soil.mapped")
                        .thenAccept(granted->getLogger().info("WITNESS permission worker-to-owner grant="+granted));
            }
        }
    }
    @EventHandler public void click(PlayerInteractEvent e) {
        if (!Boolean.getBoolean("soilcheck.clicks")) return;
        var b=Objects.requireNonNull(e.getClickedBlock());
        int x=b.getX(),y=b.getY(),z=b.getZ();
        if (x==25 && y==64 && z==8) {
            var hit=Objects.requireNonNull(e.getClickedPosition());
            if (!Bukkit.isPrimaryThread() || !e.hasBlock() || e.hasItem() || e.isCancelled() ||
                    !e.getPlayer().getName().equals("SoilAudience") ||
                    e.getPlayer().getGameMode()!=org.bukkit.GameMode.CREATIVE ||
                    e.getAction()!=org.bukkit.event.block.Action.RIGHT_CLICK_BLOCK ||
                    e.getHand()!=org.bukkit.inventory.EquipmentSlot.HAND || b.getType()!=org.bukkit.Material.RED_BED ||
                    e.getBlockFace()!=org.bukkit.block.BlockFace.UP || hit.getX()!=0.5 || hit.getY()!=0.5625 ||
                    hit.getZ()!=0.5) throw new AssertionError("Incorrect sleep test bed context");
            return;
        }
        boolean shared=x==8 && y==70 && z==12 && b.getType()==org.bukkit.Material.CHEST;
        boolean observer=shared && e.getPlayer().getName().equals("SoilAudience");
        if (!Bukkit.isPrimaryThread() || !e.hasBlock() || !observer && !e.getPlayer().getName().equals("SoilTester"))
            throw new AssertionError("Block click thread or player");
        if (z==16 && (x==20 && y==64 || (x==21 || x==22) && y==63)) return; // BlockCallbackProbe
        if (e.getAction()==org.bukkit.event.block.Action.LEFT_CLICK_BLOCK) {
            if (x==12 && y==64 && z==12 && b.getType()==org.bukkit.Material.STONE &&
                    e.getHand()==org.bukkit.inventory.EquipmentSlot.HAND &&
                    e.getBlockFace()==org.bukkit.block.BlockFace.WEST && e.getClickedPosition()==null &&
                    e.getPlayer().getGameMode()==org.bukkit.GameMode.SURVIVAL) return; // BreakDropsProbe
            if (y!=64 || z!=1 || x<5 || x>8 || b.getType()!=org.bukkit.Material.STONE
                    || e.getHand()!=org.bukkit.inventory.EquipmentSlot.HAND
                    || e.getBlockFace()!=org.bukkit.block.BlockFace.NORTH || e.getClickedPosition()!=null)
                throw new AssertionError("Left click context");
            if (x==5) e.setUseItemInHand(Event.Result.DENY);
            if (x==6) e.setCancelled(true);
            getLogger().info("WITNESS click left "+x);
            return;
        }
        var hit=Objects.requireNonNull(e.getClickedPosition());
        if (e.getAction()!=org.bukkit.event.block.Action.RIGHT_CLICK_BLOCK
                || e.getBlockFace()!=org.bukkit.block.BlockFace.UP || hit.getX()!=0.5 || hit.getY()!=1 || hit.getZ()!=0.5)
            throw new AssertionError("Right click context");
        if (y==70 && z==12 && (x==8 && switch (b.getType()) {
            case CHEST, BARREL, HOPPER, DISPENSER, DROPPER -> true;
            default -> false;
        } || x==9 && b.getType()==org.bukkit.Material.TRAPPED_CHEST)) {
            // The returning tester may still hold the saved stick during the two-viewer case.
            boolean stick=shared && !observer && e.hasItem() && e.getItem().getType()==org.bukkit.Material.STICK;
            if (e.getPlayer().getGameMode()!=org.bukkit.GameMode.CREATIVE || e.isCancelled() || e.hasItem() && !stick ||
                    e.getHand()!=org.bukkit.inventory.EquipmentSlot.HAND)
                throw new AssertionError("Native chest use");
            return;
        }
        if (z==3 && y==64 && x==7 && b.getType()==org.bukkit.Material.CHEST &&
                e.getPlayer().getGameMode()==org.bukkit.GameMode.SPECTATOR) return;
        if (z==2 && y==64 && (x==9 || x==10) && b.getType()==org.bukkit.Material.CHEST) {
            if (e.getPlayer().getGameMode()!=org.bukkit.GameMode.SPECTATOR) throw new AssertionError("Spectator");
            if (x==9) e.setUseInteractedBlock(Event.Result.DENY);
            getLogger().info("WITNESS click spectator "+(x==9?"deny":"allow"));
            return;
        }
        if (b.getType()!=org.bukkit.Material.STONE || y!=63 || !e.hasItem()
                || e.getHand()!=(x==7 ? org.bukkit.inventory.EquipmentSlot.OFF_HAND : org.bukkit.inventory.EquipmentSlot.HAND))
            throw new AssertionError("Incorrect or lossy click payload");
        var held=Objects.requireNonNull(e.getItem());
        if (z==-2 && (x==5 || x==6)) {
            if (held.getType()!=org.bukkit.Material.OAK_DOOR || held.getAmount()!=2)
                throw new AssertionError("Door click stack");
            return;
        }
        if (z==0 && x==9 && held.getType()==org.bukkit.Material.BRICKS && held.getAmount()==3) {
            getLogger().info("WITNESS click replaced item used");
            return;
        }
        if (held.getType()!=org.bukkit.Material.GLASS || held.getAmount()!=(x==7?3:6))
            throw new AssertionError("Incorrect item in hand");
        if (z==0 && x==9) {
            e.getPlayer().getInventory().setItemInMainHand(new org.bukkit.inventory.ItemStack(org.bukkit.Material.BRICKS,3));
            getLogger().info("WITNESS click replaced item");
        } else if (z==0 && x==6) {
            b.setType(org.bukkit.Material.ANDESITE,false);
            getLogger().info("WITNESS click replaced target");
        } else if (z==-1 && x>=5 && x<=10) {
            if (x==5) e.setUseItemInHand(Event.Result.DENY);
            if (x==8) e.setUseInteractedBlock(Event.Result.DENY);
            if (x==10) {
                if (e.useItemInHand()!=Event.Result.DENY) throw new AssertionError("Missing upstream denial");
                e.setUseItemInHand(Event.Result.ALLOW);
            }
            getLogger().info("WITNESS click right "+x+" "+e.getHand());
        } else throw new AssertionError("Unknown click");
    }
    @EventHandler public void placement(org.bukkit.event.block.BlockPlaceEvent e) {
        var b=e.getBlockPlaced();
        if (Boolean.getBoolean("soilcheck.clicks") && b.getZ()==-2 && (b.getX()==5 || b.getX()==6)) {
            if (b.getX()!=6 || !(e instanceof org.bukkit.event.block.BlockMultiPlaceEvent multi) ||
                    multi.getReplacedBlockStates().size()!=2 || b.getType()!=org.bukkit.Material.OAK_DOOR ||
                    e.getItemInHand().getType()!=org.bukkit.Material.OAK_DOOR ||
                    e.getBlockAgainst().getY()!=63 || e.getBlockAgainst().getX()!=6 || e.getBlockAgainst().getZ()!=-2)
                throw new AssertionError("Unexpected Bukkit door event");
            var heights=new HashSet<Integer>();
            for (var previous:multi.getReplacedBlockStates()) {
                if (previous.getX()!=6 || previous.getZ()!=-2 || previous.getType()!=org.bukkit.Material.AIR)
                    throw new AssertionError("Incorrect door snapshot");
                heights.add(previous.getY());
            }
            if (!heights.equals(Set.of(64,65))) throw new AssertionError("Incorrect door halves");
            getLogger().info("WITNESS change door 6 Bukkit");
            return;
        }
        if (b.getY()==64 && b.getZ()==-1 && b.getX()==9 && b.getType()==org.bukkit.Material.GRANITE) {
            e.setCancelled(true);
            throw new AssertionError("A native item was exposed as an ordinary placement");
        }
        if (b.getY()!=64 || b.getZ()!=-1 || b.getX()<6 || b.getX()>8) return;
        if (b.getType()!=org.bukkit.Material.GLASS || e.getItemInHand().getType()!=org.bukkit.Material.GLASS ||
                e.getBlockReplacedState().getType()!=org.bukkit.Material.AIR ||
                e.getBlockReplacedState().getBlockData().getMaterial()!=org.bukkit.Material.AIR ||
                e.getBlockAgainst().getY()!=63 || e.getBlockAgainst().getX()!=b.getX() ||
                e.getBlockAgainst().getType()!=org.bukkit.Material.STONE ||
                e.getBlockAgainst().getFace(b)!=org.bukkit.block.BlockFace.UP || !Bukkit.isPrimaryThread())
            throw new AssertionError("Placement context");
        if (b.getX()==6) e.setCancelled(true);
        if (b.getX()==7) e.setBuild(false);
        getLogger().info("WITNESS placement "+b.getX()+" "+e.getHand());
    }
    @EventHandler public void mode(PlayerGameModeChangeEvent e) {
        if (e.getNewGameMode()==org.bukkit.GameMode.ADVENTURE) {
            e.setCancelled(true);
            getLogger().info("WITNESS game mode cancelled");
        }
    }
    @EventHandler public void teleport(PlayerTeleportEvent e) {
        if (e.getCause()!=PlayerTeleportEvent.TeleportCause.PLUGIN) return;
        if (e.getTo().getBlockX()==11) e.setCancelled(true);
        if (e.getTo().getBlockX()==12) e.setTo(new org.bukkit.Location(e.getFrom().getWorld(),7.5,64,0.5));
    }
    @EventHandler public void intercept(PlayerCommandPreprocessEvent e) {
        if (e.getMessage().equals("/soilhello blocked")) {
            e.setCancelled(true);
            e.getPlayer().sendMessage("WITNESS command cancelled");
        }
        if (e.getMessage().equals("/soilhello redirected")) e.setMessage("/soilhello rewritten");
    }
    private org.bukkit.Tag<org.bukkit.Material> heldTag;
    private Set<org.bukkit.Material> initialMembers;
    private org.bukkit.Material originalMember;
    private void tags(Player player,String key) {
        var id=Objects.requireNonNull(org.bukkit.NamespacedKey.fromString("soilcheck:fixture"));
        var expected=org.bukkit.Material.valueOf(key.toUpperCase(Locale.ROOT));
        var tag=Objects.requireNonNull(Bukkit.getTag("blocks",id,org.bukkit.Material.class));
        if (heldTag==null) {
            heldTag=tag;
            initialMembers=tag.getValues();
            originalMember=expected;
        }
        var found=false;
        for (var candidate:Bukkit.getTags("blocks",org.bukkit.Material.class)) {
            if (!candidate.getKey().equals(id)) continue;
            if (found || !candidate.getValues().equals(Set.of(expected))) throw new AssertionError("Stale tag enumeration");
            found=true;
        }
        if (!found || !heldTag.isTagged(expected) || !heldTag.getValues().equals(Set.of(expected)) ||
                !tag.getValues().equals(Set.of(expected)) || !initialMembers.equals(Set.of(originalMember)))
            throw new AssertionError("Stale tag snapshot");
        player.sendMessage("WITNESS bound registry tag "+key);
    }
    private static void expectNative(Runnable change) {
        try { change.run(); }
        catch (UnsupportedOperationException expected) { return; }
        throw new AssertionError("Lossy native conversion was allowed");
    }
    private void nativeItems(Player player) {
        if (Boolean.getBoolean("soilcheck.clicks") && player.getName().equals("SoilTester")) {
            var top=Bukkit.createInventory(null,9,"Soil opening defaults");
            top.setItem(8,new org.bukkit.inventory.ItemStack(org.bukkit.Material.DIAMOND_SWORD));
            try (var ignored=endpoint.listen("openingclear",(sender,data)->{
                if (!sender.equals("mod:soilcheck") || !Bukkit.isPrimaryThread() ||
                        !text(data).equals(player.getUniqueId().toString())) throw new AssertionError("Wrong opening session");
                try { top.clear(8); }
                catch (IllegalStateException stale) { throw new AssertionError("Opening default tag rejected a valid clear",stale); }
                return data;
            })) {
                var view=player.openInventory(top);
                if (view==null || view.getTopInventory()!=top || !top.isEmpty()) throw new AssertionError("Missing opening clear");
                view.close();
            }
        }
        var inv=player.getInventory();
        try {
            var reply=endpoint.call("mod:soilcheck/fresh",bytes(player.getUniqueId().toString()));
            if (!text(reply).equals("installed")) throw new AssertionError("Missing Forge capability fixture");
        } catch (Exception error) { throw new IllegalStateException(error); }
        if (inv.firstEmpty()!=1 || inv.first(org.bukkit.Material.BRICK)!=-1 ||
                !inv.all(org.bukkit.Material.BRICK).isEmpty() || inv.contains(org.bukkit.Material.BRICK))
            throw new AssertionError("A native stack was treated as a vanilla stack");
        expectNative(()->inv.getItem(6));
        expectNative(()->inv.setItem(6,null));
        expectNative(()->inv.getItem(7));
        try {
            var reply=endpoint.call("mod:soilcheck/persist",bytes(player.getUniqueId().toString()));
            if (!text(reply).equals("marked")) throw new AssertionError("No stored native value");
        } catch (Exception error) { throw new IllegalStateException(error); }
        var brick=new org.bukkit.inventory.ItemStack(org.bukkit.Material.BRICK,2);
        var diamond=new org.bukkit.inventory.ItemStack(org.bukkit.Material.DIAMOND,1);
        expectNative(()->inv.addItem(diamond,brick.clone()));
        if (inv.firstEmpty()!=1 || inv.contains(org.bukkit.Material.DIAMOND))
            throw new AssertionError("Partial inventory write before native item rejection");
        var left=inv.removeItem(brick).get(0);
        if (left==null || left.getAmount()!=2) throw new AssertionError("Removed a capability stack");
        try {
            inv.setStorageContents(new org.bukkit.inventory.ItemStack[0]);
            throw new AssertionError("Bulk write replaced a native stack");
        } catch (UnsupportedOperationException expected) {}
        var block=player.getWorld().getBlockAt(3,82,3);
        if (block.isEmpty() || block.isLiquid() ||
                !block.getState().getBlockData().getAsString().equals("soilcheck:probe_block"))
            throw new AssertionError("Missing namespaced block snapshot");
        block.setBlockData(block.getBlockData(),false);
        expectNative(()->block.setType(org.bukkit.Material.AIR,false));
        expectNative(()->block.setBlockData(Bukkit.createBlockData("minecraft:glass"),false));
        var chest=player.getWorld().getBlockAt(5,82,3);
        expectNative(()->chest.setType(org.bukkit.Material.AIR,false));
        String facing=chest.getBlockData().getAsString().contains("facing=east") ? "west" : "east";
        chest.setBlockData(Bukkit.createBlockData("minecraft:chest[facing="+facing+"]"),false);
        expectNative(()->chest.setBlockData(Bukkit.createBlockData("minecraft:glass"),false));
        var protectedChest=player.getWorld().getBlockAt(9,82,3);
        expectNative(()->protectedChest.setType(org.bukkit.Material.AIR,false));
        var sealed=player.getWorld().getBlockAt(13,82,3);
        expectNative(()->sealed.setType(org.bukkit.Material.AIR,false));
        sealed.setBlockData(Bukkit.createBlockData("minecraft:barrel[facing="+facing+"]"),false);
        expectNative(()->sealed.setBlockData(Bukkit.createBlockData("minecraft:glass"),true));
        var regularChest=player.getWorld().getBlockAt(11,82,3);
        regularChest.setType(org.bukkit.Material.GLASS,false);
        if (regularChest.getType()!=org.bukkit.Material.GLASS) throw new AssertionError("Vanilla chest write failed");
        player.sendMessage("WITNESS native inventory and block preserved");
    }
    @Override public boolean onCommand(CommandSender sender,Command cmd,String label,String[] args) {
        if (sender instanceof ConsoleCommandSender && Boolean.getBoolean("soilcheck.safeStop") &&
                args.length==1 && args[0].equals("releaseLogin")) {
            preLoginGate.countDown();
            return true;
        }
        if (!(sender instanceof Player p)) return true;
        if (sessionExit!=null && args.length==1 && args[0].equals("sessionexit")) {
            sessionExit.arm(p);
            return true;
        }
        if (args.length==1 && PreviewProbe.COMMANDS.contains(args[0])) {
            if (!p.getName().equals("SoilTester") || !PreviewProbe.available(endpoint)) return true;
            if (args[0].equals("previewlate")) {
                if (preview!=null) throw new AssertionError("Preview already running");
                preview=new PreviewProbe(p,endpoint);
            }
            if (preview==null || preview.player!=p) throw new AssertionError("No matching preview session");
            preview.command(args[0]);
            if (args[0].equals("previewdone")) preview=null;
            return true;
        }
        if (Boolean.getBoolean("soilcheck.clicks") && p.getName().equals("SoilTester") &&
                args.length==1 && Set.of("menuseed","menuclear").contains(args[0])) {
            try {
                if (args[0].equals("menuseed")) {
                    if (!text(endpoint.call("mod:soilcheck/menustacks",bytes("menuwrite "+p.getUniqueId()))).equals("armed"))
                        throw new AssertionError("Missing native inventory callback");
                    try {
                        p.getInventory().addItem(new org.bukkit.inventory.ItemStack(org.bukkit.Material.DIAMOND,2),
                                new org.bukkit.inventory.ItemStack(org.bukkit.Material.GLOWSTONE_DUST,11));
                        throw new AssertionError("Stale inventory batch committed after a Forge callback");
                    } catch (IllegalStateException rejected) {
                        var marker=p.getInventory().getItem(0);
                        if (marker==null || marker.getType()!=org.bukkit.Material.EMERALD || marker.getAmount()!=5)
                            throw new AssertionError("The Forge replacement did not survive",rejected);
                    }
                    var view=p.getOpenInventory();
                    var top=view.getTopInventory();
                    var before=top.getContents();
                    if (before[26]!=null) throw new AssertionError("Occupied durability fixture slot");
                    top.setItem(26,new org.bukkit.inventory.ItemStack(org.bukkit.Material.DIAMOND_SWORD));
                    if (top.getItem(26)==null || top.getItem(26).getType()!=org.bukkit.Material.DIAMOND_SWORD)
                        throw new AssertionError("Missing undamaged sword");
                    try { top.clear(26); }
                    catch (IllegalStateException stale) { throw new AssertionError("Native default tag rejected a valid clear",stale); }
                    if (!Arrays.equals(before,top.getContents())) throw new AssertionError("Sword clear changed other slots");
                    var batch=new org.bukkit.inventory.ItemStack[27];
                    batch[26]=new org.bukkit.inventory.ItemStack(org.bukkit.Material.COPPER_INGOT,11);
                    expectNative(()->top.setContents(batch));
                    if (p.getOpenInventory()!=view || !Arrays.equals(before,top.getContents()))
                        throw new AssertionError("Rejected batch published a partial Bukkit menu");
                    try {
                        top.addItem(new org.bukkit.inventory.ItemStack(org.bukkit.Material.AMETHYST_SHARD,1) {
                            private boolean split;
                            @Override public int getAmount() {
                                if (!split) {
                                    split=true;
                                    try {
                                        if (!text(endpoint.call("mod:soilcheck/menustacks",bytes("menusplit "+p.getUniqueId()))).equals("split"))
                                            throw new AssertionError("Missing Forge split");
                                    } catch (Exception error) { throw new AssertionError(error); }
                                }
                                return super.getAmount();
                            }
                        });
                        throw new AssertionError("Menu merge overwrote an in-place Forge split");
                    } catch (IllegalStateException rejected) {
                        var left=top.getItem(0);
                        var moved=p.getInventory().getItem(1);
                        if (p.getOpenInventory()!=view || left==null || moved==null || left.getAmount()!=4 || moved.getAmount()!=2 ||
                                left.getType()!=org.bukkit.Material.AMETHYST_SHARD || moved.getType()!=left.getType())
                            throw new AssertionError("The split was not visible after rejection",rejected);
                    }
                    if (!text(endpoint.call("mod:soilcheck/menustacks",bytes("menurejoin "+p.getUniqueId()))).equals("restored"))
                        throw new AssertionError("Missing Forge restore");
                    try {
                        top.addItem(new org.bukkit.inventory.ItemStack(org.bukkit.Material.AMETHYST_SHARD,1));
                        throw new AssertionError("Menu merge committed after Forge moved its original stack");
                    } catch (IllegalStateException rejected) {
                        var moved=p.getInventory().getItem(1);
                        if (p.getOpenInventory()!=view || top.getItem(0)!=null || moved==null ||
                                moved.getType()!=org.bukkit.Material.AMETHYST_SHARD || moved.getAmount()!=6)
                            throw new AssertionError("The silent Forge move did not survive",rejected);
                    }
                    try {
                        view.setCursor(new org.bukkit.inventory.ItemStack(org.bukkit.Material.CLOCK,13));
                        throw new AssertionError("Cursor write replaced a Forge transfer");
                    } catch (IllegalStateException rejected) {
                        var held=view.getCursor();
                        if (p.getOpenInventory()!=view || held==null || held.getType()!=org.bukkit.Material.AMETHYST_SHARD ||
                                held.getAmount()!=6 || p.getInventory().getItem(1)!=null)
                            throw new AssertionError("The native cursor move did not survive",rejected);
                    }
                }
                var response=endpoint.call("mod:soilcheck/menustacks",bytes(args[0]+" "+p.getUniqueId()));
                var item=p.getOpenInventory().getTopInventory().getItem(5);
                if (args[0].equals("menuseed") ?
                        item==null || item.getType()!=org.bukkit.Material.CLAY_BALL || item.getAmount()!=3 : item!=null)
                    throw new AssertionError("A direct Forge edit was not visible in the plugin inventory");
                p.sendMessage("WITNESS menu fixtures "+text(response));
            } catch (Exception error) { throw new IllegalStateException(error); }
            return true;
        }
        if (args.length==2 && args[0].equals("tags")) { tags(p,args[1]);return true; }
        if (args.length==1 && args[0].equals("native")) { nativeItems(p);return true; }
        if (args.length>0 && args[0].equals("parallel")) {
            endpoint.request("mod:soilregioncheck/sum",bytes("go")).whenComplete((data,error)->{
                if (error!=null) {
                    getLogger().log(java.util.logging.Level.SEVERE,"WITNESS region failure",error);
                    return;
                }
                if (!Bukkit.isPrimaryThread() || Thread.currentThread().getContextClassLoader()!=getClassLoader())
                    throw new AssertionError("wrong reply context");
                sender.sendMessage("WITNESS region "+text(data));
            });
            sender.sendMessage("WITNESS region request returned");
            return true;
        }
        if (args.length==1 && args[0].equals("close")) {
            if (!Bukkit.isPrimaryThread()) throw new AssertionError("Close inventory thread");
            p.closeInventory();
            getLogger().info("WITNESS click spectator close");
            return true;
        }
        if (args.length>0 && args[0].equals("move")) {
            p.setGameMode(org.bukkit.GameMode.ADVENTURE);
            if (p.getGameMode()!=org.bukkit.GameMode.CREATIVE) throw new AssertionError("mode not protected");
            if (p.teleport(new org.bukkit.Location(p.getWorld(),11,64,0))) throw new AssertionError("teleport not cancelled");
            if (!p.teleport(new org.bukkit.Location(p.getWorld(),12,64,0)) || p.getLocation().getX()!=7.5)
                throw new AssertionError("teleport not redirected");
            sender.sendMessage("WITNESS teleport cancelled and redirected");
            return true;
        }
        if (args.length>0 && args[0].equals("alias")) {
            try {
                String nativeResult=text(endpoint.call("mod:soilcheck/alias",bytes(p.getUniqueId().toString())));
                sender.sendMessage("WITNESS mapped="+p.hasPermission("soil.mapped")+" direct="+
                        p.hasPermission("soilcheck.granted")+" "+nativeResult);
            } catch(Exception ex) { throw new IllegalStateException(ex); }
            return true;
        }
        if (args.length>0 && args[0].equals("state")) {
            var block=p.getWorld().getBlockAt(8,64,2);
            var data=Bukkit.createBlockData("minecraft:oak_stairs[facing=west,half=top]");
            block.setBlockData(data,false);
            if (!block.getBlockData().matches(data)) throw new AssertionError("State round trip");
            sender.sendMessage("WITNESS block state "+block.getBlockData().getAsString());
            return true;
        }
        if (args.length>0 && args[0].equals("items")) {
            var inv=p.getInventory();
            var item=inv.getItem(0);
            if (item==null || item.getType()!=org.bukkit.Material.PAPER || item.getAmount()!=3)
                throw new AssertionError("Inventory read");
            var meta=item.getItemMeta();
            if (!"SoilOriginal".equals(meta.getDisplayName())) throw new AssertionError("Missing tag "+meta);
            meta.setCustomModelData(725);
            meta.setDisplayName("SoilEdited");
            item.setAmount(4);
            if (!item.setItemMeta(meta)) throw new AssertionError("ItemMeta");
            inv.setItem(0,item);
            var stack=new org.bukkit.inventory.ItemStack(org.bukkit.Material.DIAMOND,65);
            if (!inv.addItem(stack).isEmpty() || !inv.contains(org.bukkit.Material.DIAMOND,65))
                throw new AssertionError("Inventory stack split");
            if (!inv.removeItem(new org.bukkit.inventory.ItemStack(org.bukkit.Material.DIAMOND,63)).isEmpty())
                throw new AssertionError("Inventory removal");
            if (inv.contains(org.bukkit.Material.DIAMOND,3) || !inv.contains(org.bukkit.Material.DIAMOND,2))
                throw new AssertionError("Wrong item count");
            p.sendMessage("WITNESS inventory SoilEdited diamonds=2");
            return true;
        }
        if (args.length>0 && args[0].equals("revoke")) {
            var attachment=grants.remove(p.getUniqueId());
            if (attachment!=null) attachment.remove();
        }
        UUID id=p.getUniqueId();
        String local="plugin="+p.hasPermission("soilcheck.build")+","+p.hasPermission("soilcheck.denied")+
                ","+p.hasPermission("soilcheck.exported");
        try {
            var reply=endpoint.call("mod:soilcheck/check",bytes(id.toString()));
            p.sendMessage("WITNESS "+local+" "+text(reply));
        } catch (Exception e) { throw new IllegalStateException(e); }
        return true;
    }
}

package example.soilprobe;

import java.lang.reflect.InvocationTargetException;
import java.util.UUID;
import net.Zrips.CMILib.CMILib;
import net.Zrips.CMILib.ActionBar.CMIActionBar;
import net.Zrips.CMILib.GUI.CMIGui;
import net.Zrips.CMILib.GUI.CMIGuiButton;
import net.Zrips.CMILib.GUI.GUIManager.GUIClickType;
import net.Zrips.CMILib.GUI.GUIManager.GUIFieldType;
import net.Zrips.CMILib.NBT.CMINBT;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerPickupItemEvent;
import org.bukkit.event.player.PlayerSwapHandItemsEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.plugin.java.JavaPlugin;

/** External consumer of the public CMILib API. Test server only. */
public final class LibraryProbe extends JavaPlugin {
    private ProbeGui gui;
    private static void require(boolean ok,String feature) {
        if (!ok) throw new IllegalStateException("CMILib check failed: "+feature);
    }
    private static void requireMainhand(ItemStack stack,int count) {
        require(stack!=null && stack.getType()==Material.GRANITE && stack.getAmount()==count,
                "main hand stack "+count);
        var tags=new CMINBT(stack);
        require("drop".equals(tags.getString("SoilMainhand")) && !tags.hasNBT("CMIGUIIcon"),"ordinary main hand");
    }
    private static void requireOffhand(ItemStack stack,String action) {
        require(stack!=null && stack.getType()==Material.STONE && stack.getAmount()==2,"offhand stack "+action);
        var tags=new CMINBT(stack);
        require("LIProtection".equals(tags.getString("CMIGUIIcon")) &&
                "control".equals(tags.getString("SoilOffhand")),"offhand tags "+action);
    }
    private static void requirePrivateIconScan(Player player,PlayerInventory inventory) {
        require(inventory.getHolder()==player && player.getInventory()==inventory,"current player inventory");
        try {
            Class.forName("dev.soil.runtime.CmiAccess").getMethod("iconCandidates",PlayerInventory.class)
                    .invoke(null,inventory);
            throw new IllegalStateException("External plugin accessed the CMILib icon scan");
        } catch (InvocationTargetException failure) {
            if (!(failure.getCause() instanceof IllegalCallerException))
                throw new IllegalStateException("Unexpected CMILib icon scan failure",failure.getCause());
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException("Could not invoke the CMILib icon scan",failure);
        }
    }
    // One disposable non-operator account, one menu per server start. The probe
    // only observes cancellation. CMILib alone handles and locks the button.
    @SuppressWarnings("deprecation") // The pinned GUIListener uses PlayerPickupItemEvent.
    private final class ProbeGui extends CMIGui implements Listener {
        private final String version;
        private int stage;
        private PlayerPickupItemEvent pendingPickup;
        private UUID blockedItem;
        private PlayerDropItemEvent pendingDrop;
        private int handActions;
        ProbeGui(Player player,String version,ItemStack stone) {
            super(player);
            this.version=version;
            setInvSize(3);
            setTitle("Soil CMILib");
            setAllowItemPickup(false);
            addButton(new CMIGuiButton(13,GUIFieldType.Locked,stone) {
                @Override public void click(GUIClickType type) {
                    require(type==GUIClickType.Left && isLocked() && getGui()==ProbeGui.this,"locked left click");
                    witness(2,"left 13");
                }
            });
        }
        private void witness(int next,String action) {
            var player=getPlayer();
            require(Bukkit.isPrimaryThread() && Bukkit.getPlayer(player.getUniqueId())==player,"GUI session");
            if (++stage!=next) {
                getLogger().info("WITNESS cmilib gui "+version+" unexpected "+action);
                throw new IllegalStateException("CMILib GUI callback order "+action);
            }
            var top=getInv();
            var icon=top.getItem(13);
            require(top.getHolder()==null && top.getSize()==27 && icon!=null &&
                    icon.getType()==Material.STONE && icon.getAmount()==3,"GUI contents "+action);
            // Both pinned CMILib releases add this tag themselves to locked icons.
            require("LIProtection".equals(new CMINBT(icon).getString("CMIGUIIcon")),"GUI lock tag "+action);
            var inventory=player.getInventory();
            if (next<5) require(inventory.isEmpty(),"GUI item escaped");
            else {
                // CMILib is on the close callback stack, but this direct caller is the consumer.
                if (next==5) requirePrivateIconScan(player,inventory);
                // A private scan for locked icons must not turn native slots into
                // empty Bukkit slots for a normal plugin, even during close.
                try {
                    inventory.getItem(15);
                    throw new IllegalStateException("native GUI stack exposed");
                } catch (UnsupportedOperationException expected) {}
                try {
                    inventory.getContents();
                    throw new IllegalStateException("native inventory exposed");
                } catch (UnsupportedOperationException expected) {}
                var plain=inventory.getItem(17);
                require(plain!=null && plain.getType()==Material.STONE && plain.getAmount()==3 &&
                        !plain.hasItemMeta(),"unmarked stone");
                var marked=inventory.getItem(16);
                if (next==5) require(marked!=null && marked.getAmount()==3 &&
                        "LIProtection".equals(new CMINBT(marked).getString("CMIGUIIcon")),"GUI icon before close cleanup");
                else require(marked==null,"locked GUI icon remained");
                requireOffhand(inventory.getItemInOffHand(),action);
            }
            if (next<6) {
                require(player.getOpenInventory().getTopInventory()==top,"GUI view "+action);
                // The close callback can still inspect the retiring view after
                // the native window has left the set of active viewers.
                if (next<5) require(top.getViewers().equals(java.util.List.of(player)),"active GUI "+action);
            } else {
                require(top.getViewers().isEmpty() && CMILib.getInstance().getGUIManager().getGui(player)==null,
                        "GUI cleanup");
            }
            getLogger().info("WITNESS cmilib gui "+version+" "+action);
        }
        @Override public void onOpen() { witness(1,"open"); }
        private void cancelledHandAction(String action,boolean cancelled,boolean async) {
            var player=getPlayer();
            require(stage==4 && blockedItem!=null && !async && Bukkit.isPrimaryThread() && cancelled &&
                    Bukkit.getPlayer(player.getUniqueId())==player &&
                    CMILib.getInstance().getGUIManager().getGui(player)==this &&
                    player.getOpenInventory().getTopInventory()==getInv(),"cancelled hand action "+action);
            handActions++;
            getLogger().info("WITNESS cmilib hand "+version+" "+action);
        }
        // CMILib handles drops at HIGHEST. The ordinary stack must reach it uncancelled.
        @EventHandler(priority=EventPriority.NORMAL)
        public void beforeDrop(PlayerDropItemEvent event) {
            if (event.getPlayer()!=getPlayer()) return;
            require(!event.isCancelled() && pendingDrop==null,"fresh drop attempt");
            pendingDrop=event;
        }
        @EventHandler(priority=EventPriority.MONITOR)
        public void afterDrop(PlayerDropItemEvent event) {
            if (event.getPlayer()!=getPlayer()) return;
            require(event==pendingDrop && handActions<2,"drop order");
            pendingDrop=null;
            int count=handActions==0?1:5;
            requireMainhand(event.getItemDrop().getItemStack(),count);
            cancelledHandAction("drop "+count,event.isCancelled(),event.isAsynchronous());
        }
        @EventHandler(priority=EventPriority.MONITOR)
        public void afterSwap(PlayerSwapHandItemsEvent event) {
            if (event.getPlayer()!=getPlayer()) return;
            require(handActions==2,"swap order");
            // Bukkit exposes the proposed stacks in their destination hands.
            requireOffhand(event.getMainHandItem(),"swap");
            requireMainhand(event.getOffHandItem(),5);
            cancelledHandAction("swap 2 5",event.isCancelled(),event.isAsynchronous());
        }
        @EventHandler(priority=EventPriority.LOWEST)
        public void beforePickup(PlayerPickupItemEvent event) {
            if (event.getPlayer()!=getPlayer()) return;
            var stack=event.getItem().getItemStack();
            if (stack.getType()!=Material.FLINT || !"cmilib".equals(new CMINBT(stack).getString("SoilPickup"))) return;
            require(Bukkit.isPrimaryThread() && !event.isAsynchronous() && pendingPickup==null &&
                    stack.getAmount()==1 && !event.isCancelled() && event.getItem().getPickupDelay()==0,
                    "fresh pickup attempt");
            pendingPickup=event;
        }
        @EventHandler(priority=EventPriority.MONITOR)
        public void afterPickup(PlayerPickupItemEvent event) {
            if (event!=pendingPickup) return;
            pendingPickup=null;
            var player=getPlayer();
            var item=event.getItem();
            var current=CMILib.getInstance().getGUIManager().getGui(player);
            require(Bukkit.getPlayer(player.getUniqueId())==player && player.getInventory().isEmpty(),
                    "pickup session before native transfer");
            if (stage==4) {
                require(blockedItem==null && current==this && !isAllowItemPickup() &&
                        player.getOpenInventory().getTopInventory()==getInv() &&
                        event.isCancelled() && item.getPickupDelay()>=20,"CMILib blocked pickup");
                blockedItem=item.getUniqueId();
                getLogger().info("WITNESS cmilib pickup "+version+" blocked "+item.getPickupDelay());
            } else {
                require(stage==6 && current==null && item.getUniqueId().equals(blockedItem) &&
                        !event.isCancelled() && item.getPickupDelay()==0,"same item allowed after close");
                getLogger().info("WITNESS cmilib pickup "+version+" allowed");
            }
        }
        @EventHandler(priority=EventPriority.MONITOR)
        public void monitor(InventoryClickEvent event) {
            if (event.getInventory()!=getInv()) return;
            require(!event.isAsynchronous() && event.getWhoClicked()==getPlayer() &&
                    event.getClickedInventory()==getInv() && event.getRawSlot()==13 && event.getSlot()==13 &&
                    event.getClick()==ClickType.LEFT && event.getAction()==InventoryAction.PICKUP_ALL &&
                    event.isCancelled(),"CMILib cancelled the native click");
            witness(3,"cancelled 13");
            // The library schedules another icon scan on click. Wait past it
            // before seeding the storage and offhand stacks for the close scan.
            Bukkit.getScheduler().runTask(LibraryProbe.this,()->witness(4,"settled"));
        }
        @Override public void onClose() { witness(5,"close"); }
    }
    @Override public boolean onCommand(CommandSender sender,Command cmd,String label,String[] args) {
        if (!(sender instanceof Player player) || args.length!=1) return false;
        var library=CMILib.getInstance();
        require(library!=null && library.isEnabled(),"lifecycle");
        var reflections=library.getReflectionManager();
        var stone=new ItemStack(Material.STONE,3);
        switch(args[0]) {
            case "resolve" -> {
                var result=library.getItemManager().getItem("stone").getItemStack();
                require(result.getType()==Material.STONE,"item resolution");
                require("Stone".equals(reflections.getItemMinecraftName(stone)),"localized name");
            }
            case "player" -> {
                require(reflections.getPlayerHandle(player)!=null,"player handle");
                require(reflections.getPlayerConnection(player)!=null,"connection");
            }
            case "tags" -> {
                var original=new CMINBT(stone);
                var copy=(ItemStack)original.setString("SoilProbe","verified");
                require(copy.getType()==Material.STONE && copy.getAmount()==3,"stack survives tag change");
                var nbt=new CMINBT(copy);
                require("verified".equals(nbt.getString("SoilProbe")),"tag write and read");
                require(new CMINBT(stone).getString("SoilProbe")==null ||
                        new CMINBT(stone).getString("SoilProbe").isEmpty(),"detached stack");
            }
            case "texture" -> {
                var head=new ItemStack(Material.PLAYER_HEAD);
                var tagged=reflections.setSkullTexture(head,"SoilProbe","e30=");
                require(tagged!=null && tagged.getType()==Material.PLAYER_HEAD &&
                        new CMINBT(tagged).hasNBT("SkullOwner"),"skull tag");
            }
            case "overlay" -> {
                // 1.6 uses the CMILib raw message parser for overlays. In 1.5
                // action bars take plain text.
                boolean tagged=library.getDescription().getVersion().startsWith("1.6.");
                CMIActionBar.send(player,tagged?"<T>SoilLibraryOverlay</T>":"SoilLibraryOverlay");
            }
            case "gui","guicheck" -> {
                var version=library.getDescription().getVersion();
                require(cmd.getName().equals("soilcmiprobe") && player.getName().equals("SoilAmber") &&
                        !player.isOp() && java.util.Set.of("1.6.1.6","1.5.9.6").contains(version),"GUI fixture");
                if (args[0].equals("gui")) {
                    require(gui==null && library.getGUIManager().getGui(player)==null &&
                            player.getInventory().isEmpty(),"fresh GUI session");
                    gui=new ProbeGui(player,version,stone);
                    getServer().getPluginManager().registerEvents(gui,this);
                    gui.open();
                    require(gui.stage==1 && library.getGUIManager().getGui(player)==gui,"CMILib opened GUI");
                } else {
                    require(gui!=null && gui.getPlayer()==player,"same GUI player");
                    gui.witness(6,"verified");
                }
            }
            default -> { return false; }
        }
        sender.sendMessage("SoilLibraryOK "+args[0]);
        return true;
    }
}

package check.mod;

import java.util.Objects;
import net.minecraft.server.TickTask;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ChestMenu;
import net.minecraft.world.inventory.ClickAction;
import net.minecraft.world.inventory.ContainerListener;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraftforge.event.ItemStackedOnOtherEvent;
import net.minecraftforge.event.entity.player.PlayerContainerEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Exercise reentry through Forge callbacks on the disposable bridge server. */
public final class MenuReentry {
    private static final Logger LOG=LoggerFactory.getLogger("SoilCheck");
    private int opens,armedWindow;
    private ChestMenu broadcastWindow;
    private int broadcastOpens,broadcastWrites;

    private static boolean stone(ItemStack stack,int count) {
        return stack.is(Items.STONE) && stack.getCount()==count;
    }
    private static boolean diamond(ItemStack stack) {
        return stack.is(Items.DIAMOND) && stack.getCount()==1;
    }
    private static void checkBroadcast(ServerPlayer player,ChestMenu menu,boolean merged) {
        if (!Objects.requireNonNull(player.getServer()).isSameThread() || player.containerMenu!=menu ||
                !player.getInventory().isEmpty() || !menu.getCarried().isEmpty() ||
                !player.inventoryMenu.getCarried().isEmpty()) throw new AssertionError("Broadcast inventory or cursor");
        var top=menu.getContainer();
        for (int i=0;i<top.getContainerSize();i++) {
            var item=top.getItem(i);
            boolean valid=switch (i) {
                case 0 -> stone(item,merged ? 64 : 7);
                case 1 -> diamond(item);
                case 2 -> merged ? stone(item,3) : item.isEmpty();
                default -> item.isEmpty();
            };
            if (!valid) throw new AssertionError("Broadcast top slot "+i+" contains "+item);
        }
    }

    // This is the menu's slot listener, not SimpleContainer's change listener.
    // It runs synchronously inside broadcastChanges, after the shift transfer.
    @SubscribeEvent public void broadcastOpen(PlayerContainerEvent.Open event) {
        if (broadcastOpens>=2 || !(event.getEntity() instanceof ServerPlayer player) ||
                !player.getGameProfile().getName().equals("SoilTester") ||
                !(event.getContainer() instanceof ChestMenu menu) || menu.getRowCount()!=4) return;
        var storage=player.getInventory();
        if (broadcastOpens==0 && (!stone(storage.getItem(9),7) || !diamond(storage.getItem(10)))) return;
        if (broadcastWindow!=null || player.isCreative() || player.isSpectator() ||
                !Objects.requireNonNull(player.getServer()).isSameThread() || player.containerMenu!=menu)
            throw new AssertionError("Broadcast open context");
        broadcastWindow=menu;
        if (++broadcastOpens==2) {
            checkBroadcast(player,menu,true);
            LOG.info("SOIL_BROADCAST_REOPENED");
            return;
        }
        var top=menu.getContainer();
        if (!top.isEmpty() || !menu.getCarried().isEmpty()) throw new AssertionError("Broadcast initial contents");
        menu.addSlotListener(new ContainerListener() {
            @Override public void dataChanged(AbstractContainerMenu source,int index,int value) {}
            @Override public void slotChanged(AbstractContainerMenu source,int raw,ItemStack stack) {
                if (raw!=0 || stack.isEmpty() || broadcastWrites!=0) return;
                if (source!=menu || broadcastWindow!=menu || player.containerMenu!=menu ||
                        !Objects.requireNonNull(player.getServer()).isSameThread() || !stone(stack,7) ||
                        !stone(top.getItem(0),7) || !top.getItem(1).isEmpty() || !storage.getItem(9).isEmpty() ||
                        !diamond(storage.getItem(10)) || !menu.getCarried().isEmpty())
                    throw new AssertionError("Broadcast did not observe the committed shift");
                broadcastWrites++;
                top.setItem(1,storage.removeItem(10,1));
                storage.setChanged();
                checkBroadcast(player,menu,false);
                LOG.info("SOIL_BROADCAST_MOVED");
            }
        });
        LOG.info("SOIL_BROADCAST_ARMED");
    }
    @SubscribeEvent public void broadcastClose(PlayerContainerEvent.Close event) {
        if (broadcastWindow==null || event.getContainer()!=broadcastWindow) return;
        if (broadcastWrites!=1 || !(event.getEntity() instanceof ServerPlayer player))
            throw new AssertionError("Broadcast closed without a slot callback");
        checkBroadcast(player,broadcastWindow,true);
        broadcastWindow=null;
        LOG.info("SOIL_BROADCAST_CLOSE_{}",broadcastOpens);
    }

    private static boolean marker(ItemStack stack) {
        return stack.is(Items.ECHO_SHARD) && stack.getCount()==5;
    }
    private static void transferred(ServerPlayer player,ChestMenu menu) {
        if (!menu.getContainer().isEmpty() || !menu.getCarried().isEmpty() ||
                !player.inventoryMenu.getCarried().isEmpty()) throw new AssertionError("Reentry top or cursor");
        var inventory=player.getInventory();
        for (int i=0;i<inventory.getContainerSize();i++) {
            var item=inventory.getItem(i);
            if (i==13 ? !marker(item) : !item.isEmpty()) throw new AssertionError("Reentry inventory slot "+i);
        }
    }

    @SubscribeEvent public void opened(PlayerContainerEvent.Open event) {
        if (opens>=2 || !(event.getEntity() instanceof ServerPlayer player) ||
                !player.getGameProfile().getName().equals("SoilTester") ||
                !(event.getContainer() instanceof ChestMenu menu) || menu.getRowCount()!=5) return;
        var top=menu.getContainer();
        if (opens==0 && !marker(top.getItem(44))) return;
        if (!Objects.requireNonNull(player.getServer()).isSameThread() || player.containerMenu!=menu ||
                player.isSpectator() || player.isCreative() || !menu.getCarried().isEmpty())
            throw new AssertionError("Reentry open context");
        if (++opens==2) {
            transferred(player,menu);
            armedWindow=menu.containerId;
            LOG.info("SOIL_REENTRY_REOPENED");
            return;
        }
        if (!player.getInventory().isEmpty()) throw new AssertionError("Reentry player not empty");
        var granite=new ItemStack(Items.GRANITE,3);
        if (granite.areCapsCompatible((net.minecraftforge.common.capabilities.CapabilityDispatcher)null))
            throw new AssertionError("Missing reentry granite capability");
        try {
            top.setItem(44,granite);
            throw new AssertionError("Forge replaced the marker with a native-only stack");
        } catch (UnsupportedOperationException expected) {
            if (!marker(top.getItem(44))) throw new AssertionError("Rejected native write lost the marker");
            LOG.info("SOIL_REENTRY_GRANITE_REJECTED");
        }
        var moved=top.removeItem(44,5);
        if (!marker(moved) || !top.isEmpty()) throw new AssertionError("Unexpected reentry contents");
        player.getInventory().setItem(13,moved);
        player.closeContainer();
        if (player.containerMenu!=player.inventoryMenu) throw new AssertionError("Forge Open failed to close");
        transferred(player,menu);
        LOG.info("SOIL_REENTRY_OPEN_CLOSED");
    }

    @SubscribeEvent(priority=EventPriority.LOWEST) public void pickup(ItemStackedOnOtherEvent event) {
        if (armedWindow==0 || !(event.getPlayer() instanceof ServerPlayer player) ||
                !player.getGameProfile().getName().equals("SoilTester") ||
                !(player.containerMenu instanceof ChestMenu menu) || menu.containerId!=armedWindow) return;
        var server=Objects.requireNonNull(player.getServer());
        // Read the actual menu and slot. Forge 47.4.32 passes the slot stack
        // first to the event constructor despite the carriedItem parameter name.
        if (!server.isSameThread() || menu.getRowCount()!=5 || event.isCanceled() ||
                event.getClickAction()!=ClickAction.PRIMARY || event.getSlot()!=menu.getSlot(49) ||
                !menu.getCarried().isEmpty() || !marker(event.getSlot().getItem()))
            throw new AssertionError("Unexpected reentry pickup context");
        transferred(player,menu);
        armedWindow=0;
        // Deliberately leave the event uncancelled. The original click must not
        // continue mutating storage once this callback has retired its menu.
        player.closeContainer();
        LOG.info("SOIL_REENTRY_STACK_CLOSED");
        // Check after the entire click unwinds, including any vanilla continuation.
        server.tell(new TickTask(server.getTickCount(),()->{
            if (player.containerMenu!=player.inventoryMenu || player.getServer()!=server)
                throw new AssertionError("Reentry pickup left an active window");
            transferred(player,menu);
            LOG.info("SOIL_REENTRY_SETTLED");
        }));
    }
}
